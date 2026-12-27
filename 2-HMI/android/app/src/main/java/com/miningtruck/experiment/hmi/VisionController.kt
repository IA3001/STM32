package com.miningtruck.experiment.hmi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.miningtruck.experiment.hmi.vision.AndroidAssetLoader
import com.miningtruck.experiment.hmi.vision.CameraFrameSource
import com.miningtruck.experiment.hmi.vision.CameraXFrameBinder
import com.miningtruck.experiment.hmi.vision.FrameOutcome
import com.miningtruck.experiment.hmi.vision.FrameSource
import com.miningtruck.experiment.hmi.vision.LocalAlarmAlert
import com.miningtruck.experiment.hmi.vision.OnnxYoloSession
import com.miningtruck.experiment.hmi.vision.OverlayBox
import com.miningtruck.experiment.hmi.vision.SampleFrameSource
import com.miningtruck.experiment.hmi.vision.SamplePlayback
import com.miningtruck.experiment.hmi.vision.VisionPipeline
import com.miningtruck.experiment.hmi.vision.VisionScenario
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 驾驶视觉页的 Android 编排层：管理样本/相机帧源、单引擎 ONNX 会话、后台推理循环、
 * 声光提示、预览位图与告警横幅状态，并把满足防抖冷却的 HIGH/CRITICAL 事件经
 * [VehicleCloudViewModel.submitDetectionEvent] 上报孪生服务。
 */
internal class VisionController(
    application: Context,
    private val cloud: VehicleCloudViewModel,
    private val scope: CoroutineScope,
) {
    private val appContext: Context = application.applicationContext
    private val assetLoader = AndroidAssetLoader(appContext)
    private val alarm = LocalAlarmAlert(appContext)
    private val playback = SamplePlayback()
    private val sampleSource = SampleFrameSource(playback) { sample -> assetLoader.sampleImage(sample.assetPath) }
    private var cameraSource: CameraFrameSource? = null
    private var cameraPreview: Pair<LifecycleOwner, PreviewView>? = null
    private var running = false
    private var sampleIndex = 0
    private val worker = Executors.newSingleThreadExecutor()
    private val workerDispatcher = worker.asCoroutineDispatcher()
    private var previewKey: String? = null

    // Model sessions and frame selection are confined to the inference worker.
    private val pipeline = VisionPipeline(
        sessionFactory = { asset -> OnnxYoloSession.fromModelBytes(assetLoader.modelBytes(asset)) },
        clock = System::currentTimeMillis,
    )
    private var workerScenario: VisionScenario? = null
    private var workerConfiguration: Int? = null
    private val renderedScenarios = mutableSetOf<VisionScenario>()
    private var loopJob: Job? = null
    private var cameraBinder: CameraXFrameBinder? = null

    var scenario by mutableStateOf(VisionScenario.ADAS)
        private set
    private var enhanced by mutableStateOf(setOf(VisionScenario.HELMET))
    val usesYolo11: Boolean get() = scenario in enhanced
    var review by mutableStateOf<String?>(null)
        private set

    fun toggleModel() {
        enhanced = if (usesYolo11) enhanced - scenario else enhanced + scenario
        restartLoop()
    }

    var sourceKind by mutableStateOf(FRAME_SOURCE_SAMPLE)
        private set
    var loading by mutableStateOf(false)
        private set
    var statusText by mutableStateOf<String?>(null)
        private set
    var overlays by mutableStateOf<List<OverlayBox>>(emptyList())
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var severity by mutableStateOf<String?>(null)
        private set
    var banner by mutableStateOf<String?>(null)
        private set
    var frameWidth by mutableStateOf(0)
        private set
    var frameHeight by mutableStateOf(0)
        private set
    var fps by mutableStateOf(0f)
        private set
    /** 当前样本帧号（仅样本回放），供界面「下一张样本」后显示。 */
    var frameId by mutableStateOf<String?>(null)
        private set

    fun selectScenario(next: VisionScenario) {
        if (scenario == next) return
        scenario = next
        sampleIndex = 0
        stopCameraStream()
        startCameraStream()
        cloud.selectScenario(next.name)
        restartLoop()
    }

    fun selectFrameSource(kind: String) {
        if (sourceKind == kind) return
        sourceKind = kind
        stopCameraStream()
        startCameraStream()
        restartLoop()
    }

    fun nextSample() {
        sampleIndex++
        restartLoop()
    }

    fun onCameraError(message: String) {
        statusText = message
    }

    fun attachCamera(owner: LifecycleOwner, previewView: PreviewView) {
        stopCameraStream()
        cameraPreview = owner to previewView
        startCameraStream()
        restartLoop()
    }

    fun detachCamera(previewView: PreviewView) {
        if (cameraPreview?.second !== previewView) return
        cameraPreview = null
        stopCameraStream()
        if (sourceKind == FRAME_SOURCE_CAMERA) restartLoop()
    }

    private fun startCameraStream() {
        val (owner, view) = cameraPreview ?: return
        if (!running || sourceKind != FRAME_SOURCE_CAMERA || cameraBinder != null) return
        val source = CameraFrameSource()
        cameraSource = source
        cameraBinder = CameraXFrameBinder(appContext, owner, view, source, scenario) { message ->
            if (cameraSource === source) {
                stopCameraStream()
                restartLoop()
                onCameraError(message)
            }
        }.also { it.start() }
    }

    private fun stopCameraStream() {
        cameraSource?.close()
        cameraSource = null
        cameraBinder?.stop()
        cameraBinder = null
    }

    fun start() {
        if (running) return
        running = true
        cloud.selectScenario(scenario.name)
        startCameraStream()
        restartLoop()
    }

    fun stopLoop() {
        running = false
        stopCameraStream()
        restartLoop()
    }

    private fun clearFrame() {
        overlays = emptyList()
        severity = null
        banner = null
        alarm.stopVoice()
        review = null
        previewKey = null
        preview = null
        frameId = null
        frameWidth = 0
        frameHeight = 0
        fps = 0f
        cloud.showVisionAlert(null)
    }

    private fun restartLoop() {
        loopJob?.cancel()
        loopJob = null
        cloud.selectFrameSource(null)
        cloud.clearVisionReportStatus()
        clearFrame()
        statusText = null
        loading = false
        if (!running) return
        val camera = cameraSource
        val usingCamera = sourceKind == FRAME_SOURCE_CAMERA
        val source: FrameSource = (if (usingCamera) camera else sampleSource) ?: return
        val activeModel = usesYolo11
        val activeScenario = scenario
        loading = !usingCamera && activeScenario !in renderedScenarios
        val activeSampleIndex = sampleIndex
        loopJob = scope.launch {
            withContext(workerDispatcher) {
                if (workerScenario != activeScenario) {
                    pipeline.selectScenario(activeScenario)
                    workerScenario = activeScenario
                }
                pipeline.useYolo11(activeModel)
                pipeline.selectSource(source)
                pipeline.resetConfirmation()
                if (!usingCamera) sampleSource.selectIndex(activeSampleIndex)
            }
            var windowStart = System.currentTimeMillis()
            var framesInWindow = 0
            var reportedEpoch: Long? = null
            while (true) {
                val requestGeneration = cloud.configurationGeneration
                val truckId = cloud.truckId
                val outcome = try {
                    withContext(workerDispatcher) {
                        if (workerConfiguration != requestGeneration) {
                            workerConfiguration = requestGeneration
                            pipeline.resetConfirmation()
                        }
                        pipeline.processNext(truckId)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "视觉处理失败", error)
                    loading = false
                    statusText = "视觉推理失败：${error.message ?: error.javaClass.simpleName}"
                    null
                }
                if (outcome != null && (camera == null || camera.isStreaming(outcome.streamEpoch))) {
                    if (reportedEpoch != outcome.streamEpoch) {
                        if (reportedEpoch != null) cloud.clearVisionReportStatus()
                        reportedEpoch = outcome.streamEpoch
                        cloud.selectFrameSource(
                            outcome.frameSource,
                            camera?.let { source -> { source.isStreaming(outcome.streamEpoch) } },
                        )
                    }
                    statusText = null
                    loading = false
                    renderedScenarios += activeScenario
                    framesInWindow++
                    val now = System.currentTimeMillis()
                    if (now - windowStart >= 1_000L) {
                        fps = framesInWindow * 1000f / (now - windowStart)
                        framesInWindow = 0
                        windowStart = now
                    }
                    applyOutcome(outcome, requestGeneration)
                } else if (reportedEpoch != null && camera?.isStreaming(reportedEpoch) != true) {
                    reportedEpoch = null
                    cloud.selectFrameSource(null)
                    cloud.clearVisionReportStatus()
                    clearFrame()
                }
                delay(if (usingCamera) CAMERA_POLL_MS else SAMPLE_INTERVAL_MS)
            }
        }
    }

    private fun applyOutcome(outcome: FrameOutcome, requestGeneration: Int) {
        overlays = outcome.overlays
        frameId = outcome.frameId
        frameWidth = outcome.image.width
        frameHeight = outcome.image.height
        val key = outcome.frameKey
        if (key != null && key.startsWith("samples/")) {
            if (previewKey != key) {
                preview = decodeAssetBitmap(key)
                previewKey = key
            }
        }
        review = outcome.review
        if (outcome.emittedEvent == null) alarm.speak(outcome.ttcVoice)
        val finding = outcome.finding
        if (finding != null) {
            severity = finding.severity
            val text = outcome.bannerText
            banner = text
            cloud.showVisionAlert(text)
        } else {
            severity = null
            banner = null
            cloud.showVisionAlert(null)
        }
        outcome.emittedEvent?.let { event ->
            alarm.alert(outcome.alarmLevel)
            alarm.speak(when (event.label) {
                "head" -> "f_helmet_no"
                "Closed Eye" -> "f_eye_l1"
                "Phone" -> "f_phone"
                "Seatbelt" -> "f_belt"
                "Cigarette" -> "f_smoke"
                "pedestrian" -> "f_adas_ped"
                "animal" -> "f_adas_animal"
                "pothole" -> "f_adas_pothole"
                else -> outcome.ttcVoice ?: "f_adas_road"
            })
            cloud.submitDetectionEvent(event, requestGeneration)
        }
    }

    private fun decodeAssetBitmap(assetPath: String): Bitmap? = runCatching {
        appContext.assets.open(assetPath).use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    fun release() {
        stopLoop()
        cameraPreview = null
        worker.execute { pipeline.close() }
        workerDispatcher.close()
        alarm.close()
    }

    companion object {
        const val FRAME_SOURCE_SAMPLE = "sample"
        const val FRAME_SOURCE_CAMERA = "camera"
        private const val SAMPLE_INTERVAL_MS = 700L
        private const val CAMERA_POLL_MS = 120L
        private const val TAG = "VisionController"
    }
}
