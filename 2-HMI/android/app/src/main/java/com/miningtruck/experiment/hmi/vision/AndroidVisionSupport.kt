package com.miningtruck.experiment.hmi.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.roundToInt

/** Android 侧资产加载：读取 ONNX 模型字节与样本图画成 [RawImage]。 */
internal class AndroidAssetLoader(private val context: Context) {
    private var lastSample: Pair<String, RawImage>? = null

    fun modelBytes(assetName: String): ByteArray = context.assets.open(assetName).use { it.readBytes() }

    fun sampleImage(assetPath: String): RawImage? {
        lastSample?.let { if (it.first == assetPath) return it.second }
        val bitmap = context.assets.open(assetPath).use { BitmapFactory.decodeStream(it) } ?: return null
        val raw = bitmap.toRawImage()
        bitmap.recycle()
        lastSample = assetPath to raw
        return raw
    }
}

/** [RawImage]（ARGB_8888 像素数组）→ Bitmap，供孪生画面等无预览视图的帧源显示。 */
internal fun RawImage.toBitmap(): Bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)

/** Bitmap（任意配置）→ [RawImage]（ARGB_8888 像素数组）。 */
internal fun Bitmap.toRawImage(): RawImage {
    val argb = if (config == Bitmap.Config.ARGB_8888) this else copy(Bitmap.Config.ARGB_8888, false)
    val pixels = IntArray(argb.width * argb.height)
    argb.getPixels(pixels, 0, argb.width, 0, 0, argb.width, argb.height)
    if (argb !== this) argb.recycle()
    return RawImage(argb.width, argb.height, pixels)
}

/** 把 CameraX RGBA_8888 ImageProxy 复制为 [RawImage]，处理 rowStride 行填充。 */
internal fun rgbaImageProxyToRawImage(
    width: Int,
    height: Int,
    pixelStride: Int,
    rowStride: Int,
    buffer: java.nio.ByteBuffer,
): RawImage {
    val pixels = IntArray(width * height)
    val row = ByteArray(width * 4)
    for (y in 0 until height) {
        buffer.position(y * rowStride)
        if (pixelStride == 4 && rowStride == width * 4) {
            for (x in 0 until width) {
                val i = y * width + x
                val r = buffer.get().toInt() and 0xFF
                val g = buffer.get().toInt() and 0xFF
                val b = buffer.get().toInt() and 0xFF
                val a = buffer.get().toInt() and 0xFF
                pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            buffer.position(0)
        } else {
            buffer.position(y * rowStride)
            val readable = minOf(width * 4, buffer.remaining())
            buffer.get(row, 0, readable)
            for (x in 0 until width) {
                val o = x * 4
                val r = row[o].toInt() and 0xFF
                val g = row[o + 1].toInt() and 0xFF
                val b = row[o + 2].toInt() and 0xFF
                val a = row[o + 3].toInt() and 0xFF
                pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }
    return RawImage(width, height, pixels)
}

/**
 * 本地声光告警：ToneGenerator 蜂鸣 + 震动（按严重级别分级，带最短间隔节流）。
 * 仅在防抖确认并上报的事件上触发（由界面调用）。
 */
internal class LocalAlarmAlert(context: Context) {
    private val appContext = context.applicationContext
    private var voice: android.media.MediaPlayer? = null

    fun speak(key: String?) {
        if (key == null) return
        stopVoice()
        runCatching {
            val player = android.media.MediaPlayer()
            voice = player
            appContext.assets.openFd("voice/$key.wav").use {
                player.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            player.setOnPreparedListener { if (voice === it) it.start() }
            player.setOnCompletionListener { if (voice === it) stopVoice() }
            player.setOnErrorListener { failed, _, _ ->
                if (voice === failed) stopVoice()
                true
            }
            player.prepareAsync()
        }.onFailure { stopVoice() }
    }

    fun stopVoice() {
        voice?.release()
        voice = null
    }

    private var tone: ToneGenerator? = null
    private var lastPlayedAtMs = 0L

    fun alert(level: Int, nowMs: Long = System.currentTimeMillis()) {
        if (level <= 0) return
        val gap = if (level >= 2) 1_200L else 1_800L
        if (nowMs - lastPlayedAtMs < gap) return
        lastPlayedAtMs = nowMs
        runCatching {
            val generator = tone ?: ToneGenerator(AudioManager.STREAM_ALARM, 95).also { tone = it }
            val toneType = if (level >= 2) ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK
            else ToneGenerator.TONE_PROP_BEEP2
            generator.startTone(toneType, if (level >= 2) 600 else 300)
        }
        runCatching {
            val vibrator = vibrator()
            if (vibrator != null && vibrator.hasVibrator()) {
                val milliseconds = if (level >= 2) 500L else 250L
                vibrator.vibrate(
                    VibrationEffect.createOneShot(
                        milliseconds,
                        if (level >= 2) VibrationEffect.DEFAULT_AMPLITUDE
                        else (255 * 0.6f).roundToInt(),
                    ),
                )
            }
        }
    }

    private fun vibrator(): Vibrator? {
        val manager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            null
        }
        @Suppress("DEPRECATION")
        return manager ?: appContext.getSystemService(Vibrator::class.java)
    }

    fun close() {
        stopVoice()
        runCatching { tone?.release() }
        tone = null
    }
}
