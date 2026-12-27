package com.miningtruck.experiment.hmi.vision

import android.content.Context
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executors

/**
 * CameraX 实时取流绑定：PreviewView 预览 + ImageAnalysis（RGBA_8888，KEEP_ONLY_LATEST）。
 * 分析线程把帧按显示方向旋转后推入 [CameraFrameSource]；无可用相机时回调 onError。
 */
internal class CameraXFrameBinder(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView,
    private val frameSource: CameraFrameSource,
    private val scenario: VisionScenario,
    private val onError: (String) -> Unit,
) {
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var stopped = false
    private var provider: ProcessCameraProvider? = null
    private var previewUseCase: Preview? = null
    private var analysisUseCase: ImageAnalysis? = null

    fun start() {
        if (stopped) return
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                if (stopped) return@addListener
                try {
                    val provider = future.get()
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build()
                    analysis.setAnalyzer(analysisExecutor) { image -> analyze(image) }
                    this.provider = provider
                    previewUseCase = preview
                    analysisUseCase = analysis
                    val bound = bindScenarioCamera(
                        scenario,
                        hasCamera = { facing -> provider.hasCamera(facing.selector()) },
                        bind = { facing -> provider.bindToLifecycle(lifecycleOwner, facing.selector(), preview, analysis) },
                    )
                    if (!bound) onError("未找到可用摄像头，请使用测试图回放")
                } catch (error: Exception) {
                    Log.w(TAG, "相机启动失败", error)
                    onError("相机启动失败，请使用测试图回放")
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes[0]
            val rotation = image.imageInfo.rotationDegrees
            val raw = rgbaImageProxyToRawImage(
                width = image.width,
                height = image.height,
                pixelStride = plane.pixelStride,
                rowStride = plane.rowStride,
                buffer = plane.buffer,
            )
            frameSource.submit(rotateRawImage(raw, rotation))
        } catch (error: Exception) {
            Log.w(TAG, "相机帧转换失败", error)
        } finally {
            image.close()
        }
    }

    fun stop() {
        stopped = true
        analysisUseCase?.clearAnalyzer()
        val useCases = listOfNotNull(previewUseCase, analysisUseCase).toTypedArray()
        provider?.unbind(*useCases)
        analysisExecutor.shutdown()
    }

    private companion object {
        const val TAG = "CameraXFrameBinder"
    }
}

/** 把 RGBA_8888 像素数组按顺时针角度（0/90/180/270）旋转。 */
internal fun rotateRawImage(image: RawImage, degrees: Int): RawImage {
    val normalized = ((degrees % 360) + 360) % 360
    if (normalized == 0) return image
    val srcW = image.width
    val srcH = image.height
    val src = image.pixels
    val dstW = if (normalized == 90 || normalized == 270) srcH else srcW
    val dstH = if (normalized == 90 || normalized == 270) srcW else srcH
    val dst = IntArray(dstW * dstH)
    // 输出 (x,y) 对应的源像素坐标：
    // 顺时针 90°: srcX = y, srcY = srcH-1-x；180°: srcX = srcW-1-x, srcY = srcH-1-y；
    // 270°: srcX = srcW-1-y, srcY = x
    for (y in 0 until dstH) {
        for (x in 0 until dstW) {
            val sx: Int
            val sy: Int
            when (normalized) {
                90 -> {
                    sx = y
                    sy = srcH - 1 - x
                }
                180 -> {
                    sx = srcW - 1 - x
                    sy = srcH - 1 - y
                }
                else -> {
                    sx = srcW - 1 - y
                    sy = x
                }
            }
            dst[y * dstW + x] = src[sy * srcW + sx]
        }
    }
    return RawImage(dstW, dstH, dst)
}

internal enum class CameraFacing { FRONT, BACK }

private fun CameraFacing.selector(): CameraSelector = when (this) {
    CameraFacing.FRONT -> CameraSelector.DEFAULT_FRONT_CAMERA
    CameraFacing.BACK -> CameraSelector.DEFAULT_BACK_CAMERA
}

internal fun bindScenarioCamera(
    scenario: VisionScenario,
    hasCamera: (CameraFacing) -> Boolean,
    bind: (CameraFacing) -> Unit,
): Boolean {
    val (preferred, fallback) = when (scenario) {
        VisionScenario.DMS -> CameraFacing.FRONT to CameraFacing.BACK
        VisionScenario.ADAS, VisionScenario.HELMET -> CameraFacing.BACK to CameraFacing.FRONT
    }
    val facing = when {
        hasCamera(preferred) -> preferred
        hasCamera(fallback) -> fallback
        else -> return false
    }
    bind(facing)
    return true
}
