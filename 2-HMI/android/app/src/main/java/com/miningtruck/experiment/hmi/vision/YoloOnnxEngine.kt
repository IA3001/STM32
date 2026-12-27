package com.miningtruck.experiment.hmi.vision

/**
 * 检测框。坐标与送入模型的画面像素一致（原始帧坐标，非归一化）。
 */
internal data class Detection(
    val classId: Int,
    val label: String,
    val confidence: Float,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
) {
    val width: Float get() = maxOf(1f, x2 - x1)
    val height: Float get() = maxOf(1f, y2 - y1)
    val area: Float get() = width * height
}

internal data class LetterboxGeometry(
    val scale: Float,
    val padX: Float,
    val padY: Float,
    val contentWidth: Int,
    val contentHeight: Int,
)

internal data class PreprocessedFrame(
    val data: FloatArray,
    val geometry: LetterboxGeometry,
)

/**
 * 单引擎多模型 YOLOv8n ONNX 推理封装（纯 JVM 侧解码与 NMS；原生推理由 [OnnxYoloSession] 注入）。
 *
 * 模型输入 `[1,3,320,320]` float32，letterbox 到 320×320（灰边 114）、`/255`、RGB→CHW；
 * 输出 `[1,4+C,2100]`，前 4 行为归一化中心的 cx/cy/w/h，后 C 行为各类别置信度。
 */
internal class YoloOnnxEngine(
    private val labels: List<String>,
    val inputSize: Int = 320,
    val confThreshold: Float = 0.30f,
    val iouThreshold: Float = 0.45f,
) {
    fun decodeOutput(output: Array<FloatArray>, geometry: LetterboxGeometry): List<Detection> =
        decode(output, labels, geometry, confThreshold).let { preNms ->
            nms(preNms, iouThreshold)
        }

    fun detect(frame: RawImage, session: YoloSession): List<Detection> {
        val preprocessed = preprocess(frame.width, frame.height, frame.pixels, inputSize)
        val output = session.run(preprocessed.data)
        return decodeOutput(output, preprocessed.geometry)
    }

    companion object {
        const val PAD_COLOR = 114

        fun letterboxGeometry(width: Int, height: Int, size: Int): LetterboxGeometry {
            val scale = minOf(size / width.toFloat(), size / height.toFloat())
            val contentWidth = maxOf(1, kotlin.math.round(width * scale).toInt())
            val contentHeight = maxOf(1, kotlin.math.round(height * scale).toInt())
            val padX = (size - contentWidth) * 0.5f
            val padY = (size - contentHeight) * 0.5f
            return LetterboxGeometry(scale, padX, padY, contentWidth, contentHeight)
        }

        fun preprocess(width: Int, height: Int, pixels: IntArray, size: Int): PreprocessedFrame {
            val geometry = letterboxGeometry(width, height, size)
            val plane = size * size
            val inv = 1f / 255f
            val data = FloatArray(3 * plane) { PAD_COLOR * inv }
            val padValue = PAD_COLOR * inv
            val left = geometry.padX
            val top = geometry.padY
            val contentW = geometry.contentWidth
            val contentH = geometry.contentHeight
            for (dy in 0 until contentH) {
                val srcY = ((dy + 0.5f) / geometry.contentHeight * height).toInt().coerceIn(0, height - 1)
                val dstY = (top + dy).toInt().coerceIn(0, size - 1)
                for (dx in 0 until contentW) {
                    val srcX = ((dx + 0.5f) / geometry.contentWidth * width).toInt().coerceIn(0, width - 1)
                    val dstX = (left + dx).toInt().coerceIn(0, size - 1)
                    val c = pixels[srcY * width + srcX]
                    val idx = dstY * size + dstX
                    data[idx] = ((c shr 16) and 0xFF) * inv
                    data[plane + idx] = ((c shr 8) and 0xFF) * inv
                    data[2 * plane + idx] = (c and 0xFF) * inv
                }
            }
            return PreprocessedFrame(data, geometry)
        }

        /**
         * 将 `[4+C, N]` 输出解码为原图坐标。
         * 模型输出的 cx/cy/w/h 以 letterbox 的 320 像素尺度表示：`x = (cx - padX) / scale`。
         */
        fun decode(
            output: Array<FloatArray>,
            labels: List<String>,
            geometry: LetterboxGeometry,
            confThreshold: Float,
        ): List<Detection> {
            val channels = output.size
            require(channels >= 5) { "输出通道数不足：$channels" }
            val num = output[0].size
            val nc = channels - 4
            val invScale = 1f / geometry.scale
            val list = ArrayList<Detection>()
            for (i in 0 until num) {
                var best = -1
                var bestScore = 0f
                for (c in 0 until nc) {
                    val v = output[4 + c][i]
                    if (v > bestScore) {
                        bestScore = v
                        best = c
                    }
                }
                if (best < 0 || bestScore < confThreshold) continue
                val cx = output[0][i]
                val cy = output[1][i]
                val w = output[2][i]
                val h = output[3][i]
                val x1 = (cx - w * 0.5f - geometry.padX) * invScale
                val y1 = (cy - h * 0.5f - geometry.padY) * invScale
                val x2 = (cx + w * 0.5f - geometry.padX) * invScale
                val y2 = (cy + h * 0.5f - geometry.padY) * invScale
                val label = if (best < labels.size) labels[best] else "cls$best"
                list.add(Detection(best, label, bestScore, x1, y1, x2, y2))
            }
            return list
        }

        /** 逐类 NMS：按置信度降序贪心，同类 IoU > 阈值抑制。 */
        fun nms(detections: List<Detection>, iouThreshold: Float): List<Detection> {
            val sorted = detections.sortedByDescending { it.confidence }
            val removed = BooleanArray(sorted.size)
            val kept = ArrayList<Detection>()
            for (i in sorted.indices) {
                if (removed[i]) continue
                val a = sorted[i]
                kept.add(a)
                for (j in i + 1 until sorted.size) {
                    if (removed[j]) continue
                    val b = sorted[j]
                    if (a.classId == b.classId && iou(a, b) > iouThreshold) {
                        removed[j] = true
                    }
                }
            }
            return kept
        }

        fun iou(a: Detection, b: Detection): Float {
            val x1 = maxOf(a.x1, b.x1)
            val y1 = maxOf(a.y1, b.y1)
            val x2 = minOf(a.x2, b.x2)
            val y2 = minOf(a.y2, b.y2)
            val inter = maxOf(0f, x2 - x1) * maxOf(0f, y2 - y1)
            val union = a.area + b.area - inter
            return if (union <= 0f) 0f else inter / union
        }
    }
}

/** 送入引擎的原始帧：ARGB_8888 像素数组（alpha 忽略）。 */
internal class RawImage(val width: Int, val height: Int, val pixels: IntArray)

/** 原生推理会话接口，便于 JVM 测试注入合成输出张量。 */
internal interface YoloSession : AutoCloseable {
    fun run(input: FloatArray): Array<FloatArray>
}
