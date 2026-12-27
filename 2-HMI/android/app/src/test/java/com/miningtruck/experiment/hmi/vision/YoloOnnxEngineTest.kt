package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoloOnnxEngineTest {
    private val labels = listOf("helmet", "head", "person")

    @Test
    fun `letterbox 将 640x480 居中到 320 并记录缩放与偏移`() {
        val geometry = YoloOnnxEngine.letterboxGeometry(640, 480, 320)

        assertEquals(0.5f, geometry.scale, 1e-6f)
        assertEquals(320, geometry.contentWidth)
        assertEquals(240, geometry.contentHeight)
        assertEquals(0f, geometry.padX, 1e-6f)
        assertEquals(40f, geometry.padY, 1e-6f)
    }

    @Test
    fun `预处理输出 RGB 通道优先布局 灰边 114 且像素归一化`() {
        // 4x2：左两列红、右两列蓝；size=4 → scale=min(4/4,4/2)=1，内容 4x2，上下各 1 行灰边
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        val pixels = intArrayOf(red, red, blue, blue, red, red, blue, blue)
        val preprocessed = YoloOnnxEngine.preprocess(4, 2, pixels, 4)

        val geometry = preprocessed.geometry
        assertEquals(1f, geometry.scale, 1e-6f)
        assertEquals(0f, geometry.padX, 1e-6f)
        assertEquals(1f, geometry.padY, 1e-6f)
        assertEquals(4, geometry.contentWidth)
        assertEquals(2, geometry.contentHeight)

        val plane = 4 * 4
        val data = preprocessed.data
        val padValue = 114f / 255f
        // 第 0 行是上灰边
        for (x in 0 until 4) {
            assertEquals(padValue, data[x], 1e-5f)
            assertEquals(padValue, data[plane + x], 1e-5f)
            assertEquals(padValue, data[2 * plane + x], 1e-5f)
        }
        // 第 1 行内容：左红右蓝
        assertEquals(1f, data[1 * 4 + 0], 1e-5f) // R
        assertEquals(0f, data[plane + 1 * 4 + 0], 1e-5f) // G
        assertEquals(0f, data[2 * plane + 1 * 4 + 0], 1e-5f) // B
        assertEquals(0f, data[1 * 4 + 3], 1e-5f) // R blue pixel
        assertEquals(0f, data[plane + 1 * 4 + 3], 1e-5f)
        assertEquals(1f, data[2 * plane + 1 * 4 + 3], 1e-5f)
        // 第 3 行是下灰边
        assertEquals(padValue, data[3 * 4 + 0], 1e-5f)
    }

    @Test
    fun `解码 4+C 通道输出取最高类别并将框还原到原图坐标`() {
        val geometry = YoloOnnxEngine.letterboxGeometry(640, 480, 320)
        val output = Array(7) { FloatArray(4) }
        // 锚点 0：helmet 0.6 / head 0.8 / person 0.1，320 尺度中心 160,160 宽高 80
        output[0][0] = 160f
        output[1][0] = 160f
        output[2][0] = 80f
        output[3][0] = 80f
        output[4][0] = 0.6f
        output[5][0] = 0.8f
        output[6][0] = 0.1f
        // 锚点 1：低于阈值丢弃
        output[0][1] = 100f
        output[1][1] = 100f
        output[2][1] = 40f
        output[3][1] = 40f
        output[4][1] = 0.29f
        // 锚点 2：helmet 0.7
        output[0][2] = 100f
        output[1][2] = 100f
        output[2][2] = 50f
        output[3][2] = 30f
        output[4][2] = 0.7f

        val detections = YoloOnnxEngine.decode(output, labels, geometry, 0.30f)

        assertEquals(2, detections.size)
        val head = detections.single { it.label == "head" }
        assertEquals(1, head.classId)
        assertEquals(0.8f, head.confidence, 1e-5f)
        assertEquals(240f, head.x1, 1e-3f)
        assertEquals(160f, head.y1, 1e-3f)
        assertEquals(400f, head.x2, 1e-3f)
        assertEquals(320f, head.y2, 1e-3f)
        val helmet = detections.single { it.label == "helmet" }
        assertEquals(0, helmet.classId)
        assertEquals(0.7f, helmet.confidence, 1e-5f)
        assertEquals(150f, helmet.x1, 1e-3f)
        assertEquals(90f, helmet.y1, 1e-3f)
        assertEquals(250f, helmet.x2, 1e-3f)
        assertEquals(150f, helmet.y2, 1e-3f)
    }

    @Test
    fun `逐类 NMS 只抑制同类高 IoU 低置信框`() {
        val a = Detection(0, "helmet", 0.90f, 10f, 10f, 110f, 110f)
        val b = Detection(0, "helmet", 0.80f, 12f, 12f, 108f, 108f) // 同类高 IoU
        val c = Detection(1, "head", 0.70f, 10f, 10f, 110f, 110f) // 不同类不互相抑制
        val d = Detection(0, "helmet", 0.60f, 200f, 200f, 260f, 260f) // 同类不重叠

        val kept = YoloOnnxEngine.nms(listOf(b, a, c, d), 0.45f)

        assertEquals(listOf(a, c, d), kept)
    }

    @Test
    fun `NMS 对置信度降序输出并保留边界 IoU 等于阈值`() {
        // 完全相同框 IoU=1 高于阈值；构造 IoU 恰为 0.5 的两框（阈值 0.5 时保留）
        // [0,0,10,10] 与 [0,0,10,5] -> inter=50, union=100, IoU=0.5
        val strong = Detection(2, "person", 0.9f, 0f, 0f, 10f, 10f)
        val weak = Detection(2, "person", 0.5f, 0f, 0f, 10f, 5f)
        val keptAtThreshold = YoloOnnxEngine.nms(listOf(weak, strong), 0.5f)
        assertEquals(listOf(strong, weak), keptAtThreshold)

        val keptAboveThreshold = YoloOnnxEngine.nms(listOf(weak, strong), 0.49f)
        assertEquals(listOf(strong), keptAboveThreshold)
        assertFalse(keptAboveThreshold.any { it.confidence < 0.9f })
        assertTrue(keptAtThreshold.first().confidence > keptAtThreshold.last().confidence)
    }
}
