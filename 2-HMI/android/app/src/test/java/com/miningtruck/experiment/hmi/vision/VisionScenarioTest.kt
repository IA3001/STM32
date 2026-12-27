package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionScenarioTest {
    // ---------- HELMET ----------

    @Test
    fun `HELMET 裸头未被头盔覆盖判定 NO_HELMET 且严重级别固定 CRITICAL`() {
        val head = Detection(1, "head", 0.8f, 100f, 100f, 150f, 160f)
        val helmet = Detection(0, "helmet", 0.9f, 400f, 100f, 450f, 160f) // 远端不重叠

        val findings = VisionScenario.HELMET.evaluate(listOf(head, helmet), 640, 480)

        assertEquals(1, findings.size)
        val finding = findings.single()
        assertEquals("NO_HELMET", finding.eventType)
        assertEquals("CRITICAL", finding.severity)
        assertEquals("head", finding.detection.label)
        assertEquals(0.8f, finding.confidence!!, 1e-5f)
        val bbox = requireNotNull(finding.bbox)
        assertEquals(100.0 / 640.0, bbox[0], 1e-5)
        assertEquals(100.0 / 480.0, bbox[1], 1e-5)
        assertEquals(150.0 / 640.0, bbox[2], 1e-5)
        assertEquals(160.0 / 480.0, bbox[3], 1e-5)
    }

    @Test
    fun `HELMET 头盔与裸头 IoU 大于 0_4 视为覆盖不告警`() {
        val head = Detection(1, "head", 0.8f, 100f, 100f, 150f, 160f)
        val helmet = Detection(0, "helmet", 0.9f, 101f, 99f, 149f, 161f) // IoU ≈ 0.94

        val findings = VisionScenario.HELMET.evaluate(listOf(head, helmet), 640, 480)

        assertTrue(findings.isEmpty())
    }

    @Test
    fun `HELMET IoU 恰等于 0_4 不算覆盖仍告警`() {
        // 构造 IoU=0.4: [0,0,100,100] 与 [0,0,100,40] → inter=4000, union=10000, IoU=0.4
        val head = Detection(1, "head", 0.8f, 0f, 0f, 100f, 100f)
        val helmet = Detection(0, "helmet", 0.9f, 0f, 0f, 100f, 40f)

        assertEquals(0.4f, YoloOnnxEngine.iou(head, helmet), 1e-5f)
        assertEquals(1, VisionScenario.HELMET.evaluate(listOf(head, helmet), 640, 480).size)
    }

    @Test
    fun `HELMET 仅 person 框或仅 helmet 框不产生告警`() {
        val person = Detection(2, "person", 0.9f, 100f, 100f, 200f, 400f)
        val helmet = Detection(0, "helmet", 0.9f, 100f, 80f, 150f, 120f)

        assertTrue(VisionScenario.HELMET.evaluate(listOf(person), 640, 480).isEmpty())
        assertTrue(VisionScenario.HELMET.evaluate(listOf(helmet), 640, 480).isEmpty())
    }

    @Test
    fun `HELMET 取未被覆盖的 head 中置信度最高的一个`() {
        val low = Detection(1, "head", 0.5f, 10f, 10f, 40f, 50f)
        val high = Detection(1, "head", 0.9f, 300f, 100f, 360f, 180f)
        val covered = Detection(1, "head", 0.95f, 100f, 100f, 150f, 160f)
        val helmet = Detection(0, "helmet", 0.9f, 100f, 100f, 150f, 160f)

        val findings = VisionScenario.HELMET.evaluate(listOf(low, high, covered, helmet), 640, 480)

        assertEquals(1, findings.size)
        assertEquals(0.9f, findings.single().confidence!!, 1e-5f)
        assertEquals(high, findings.single().detection)
    }

    // ---------- 单目测距 ----------

    @Test
    fun `单目距离按框高公式估算行人 1_65m 在 640 宽画面`() {
        // d = 0.8 * 640 * 1.65 / 264 = 3.2 m
        val distance = VisionScenario.estimateDistance("pedestrian", 640, 264f)
        assertNotNull(distance)
        assertEquals(3.2f, distance!!, 1e-3f)
    }

    @Test
    fun `单目距离对车辆使用 1_5m 动物 0_6m 且对未知类别返回 null`() {
        // d = 0.8 * 640 * 1.5 / 120 = 6.4 m
        assertEquals(6.4f, VisionScenario.estimateDistance("vehicle", 640, 120f)!!, 1e-3f)
        // d = 0.8 * 640 * 0.6 / 60 = 5.12 m
        assertEquals(5.12f, VisionScenario.estimateDistance("animal", 640, 60f)!!, 1e-3f)
        assertNull(VisionScenario.estimateDistance("pothole", 640, 120f))
    }

    @Test
    fun `框高小于 0_04 倍图宽 时跳过测距`() {
        // 640 * 0.04 = 25.6；h=25 < 25.6 跳过测距但按风险基数判定：pedestrian 风险 3 → CRITICAL
        val tooSmall = Detection(0, "pedestrian", 0.8f, 10f, 10f, 30f, 35f) // h=25
        val findings = VisionScenario.ADAS.evaluate(listOf(tooSmall), 640, 480)
        assertEquals(1, findings.size)
        assertNull(findings.single().distanceM)
        assertEquals("CRITICAL", findings.single().severity)

        // h=26 > 25.6 参与；d = 0.8*640*1.65/26 = 32.49m 超过 20m → 不告警
        val small = Detection(0, "pedestrian", 0.8f, 10f, 10f, 30f, 36f)
        assertTrue(VisionScenario.ADAS.evaluate(listOf(small), 640, 480).isEmpty())

        // 动物先验高度低（0.6 m），同样过小的框也必须跳过而不是算出约 12 m 的距离
        assertNull(VisionScenario.estimateDistance("animal", 640, 25f))
        // 框高过小的 pothole 不参与测距，按风险基数 2 判为 HIGH（不因框小被误算成 9 m 的近距）
        val tinyPothole = Detection(1, "pothole", 0.9f, 10f, 10f, 30f, 35f)
        assertEquals("HIGH", VisionScenario.ADAS.evaluate(listOf(tinyPothole), 640, 480).single().severity)
    }

    // ---------- ADAS 风险判定 ----------

    @Test
    fun `ADAS 近距行人 小于 5 米 判定 CRITICAL 并携带距离与 bbox 归一化坐标`() {
        // h=264 → d=3.2m (<5)
        val pedestrian = Detection(0, "pedestrian", 0.74f, 192f, 136f, 320f, 400f)

        val findings = VisionScenario.ADAS.evaluate(listOf(pedestrian), 640, 480)

        assertEquals(1, findings.size)
        val finding = findings.single()
        assertEquals("ADAS_COLLISION_RISK", finding.eventType)
        assertEquals("CRITICAL", finding.severity)
        assertEquals("pedestrian", finding.detection.label)
        assertEquals(3.2f, finding.distanceM!!, 1e-2f)
        assertEquals(0.74f, finding.confidence!!, 1e-5f)
        // 归一化框 [x1/w, y1/h, x2/w, y2/h]
        val bbox = requireNotNull(finding.bbox)
        assertEquals(0.3, bbox[0], 1e-3)
        assertEquals(0.2833, bbox[1], 1e-3)
        assertEquals(0.5, bbox[2], 1e-3)
        assertEquals(0.8333, bbox[3], 1e-3)
    }

    @Test
    fun `ADAS 5 到 10 米的车辆判定 HIGH 并携带距离`() {
        // h=120 → d=0.8*640*1.5/120 = 6.4m (<10)
        val vehicle = Detection(2, "vehicle", 0.7f, 100f, 100f, 260f, 220f)

        val findings = VisionScenario.ADAS.evaluate(listOf(vehicle), 640, 480)

        assertEquals(1, findings.size)
        assertEquals("ADAS_COLLISION_RISK", findings.single().eventType)
        assertEquals("HIGH", findings.single().severity)
        assertEquals(6.4f, findings.single().distanceM!!, 1e-2f)
    }

    @Test
    fun `ADAS 10 到 20 米的行人默认不告警 位于画面下三分之一时加权为 HIGH`() {
        // h=60 → d=844.8/60 = 14.08m（10..20）
        val upper = Detection(0, "pedestrian", 0.7f, 100f, 100f, 140f, 160f) // y2=160 < 320
        assertTrue(VisionScenario.ADAS.evaluate(listOf(upper), 640, 480).isEmpty())

        val bottom = Detection(0, "pedestrian", 0.7f, 200f, 370f, 240f, 430f) // y2=430 > 320
        val findings = VisionScenario.ADAS.evaluate(listOf(bottom), 640, 480)
        assertEquals(1, findings.size)
        assertEquals("HIGH", findings.single().severity)
        assertEquals(14.08f, findings.single().distanceM!!, 1e-2f)
    }

    @Test
    fun `ADAS 超过 20 米的目标不告警`() {
        // h=40 → d=21.12m
        val far = Detection(0, "pedestrian", 0.9f, 100f, 100f, 120f, 140f)
        assertTrue(VisionScenario.ADAS.evaluate(listOf(far), 640, 480).isEmpty())
    }

    @Test
    fun `ADAS 低风险类别近距离按位置加权升级 但无风险类别不告警`() {
        // pothole 风险基数 2，框底 y2=440 > 2/3*480 → 升级为 3 → CRITICAL
        val potholeNear = Detection(1, "pothole", 0.6f, 200f, 300f, 400f, 440f)
        val findings = VisionScenario.ADAS.evaluate(listOf(potholeNear), 640, 480)
        assertEquals(1, findings.size)
        assertEquals("CRITICAL", findings.single().severity)
        assertNull(findings.single().distanceM)

        // pothole 在画面上部：风险基数 2 → HIGH
        val potholeFar = Detection(1, "pothole", 0.6f, 200f, 100f, 400f, 150f)
        assertEquals("HIGH", VisionScenario.ADAS.evaluate(listOf(potholeFar), 640, 480).single().severity)

        // name_board 风险为 0，即使距离近也不产生告警
        val nameBoard = Detection(8, "name_board", 0.9f, 10f, 10f, 300f, 320f)
        assertTrue(VisionScenario.ADAS.evaluate(listOf(nameBoard), 640, 480).isEmpty())
    }

    @Test
    fun `ADAS 多目标取严重级别最高 同级取距离最近`() {
        val nearVehicle = Detection(2, "vehicle", 0.6f, 100f, 200f, 200f, 320f) // h=120 → 6.4m HIGH
        val nearPedestrian = Detection(0, "pedestrian", 0.7f, 300f, 200f, 380f, 400f) // h=200 → 4.22m CRITICAL
        val farPothole = Detection(1, "pothole", 0.9f, 10f, 10f, 60f, 60f) // HIGH
        val findings = VisionScenario.ADAS.evaluate(listOf(nearVehicle, nearPedestrian, farPothole), 640, 480)
        assertEquals(1, findings.size)
        assertEquals("CRITICAL", findings.single().severity)
        assertEquals(nearPedestrian, findings.single().detection)
    }

    // ---------- DMS ----------

    @Test
    fun `DMS 检出 Phone 判定 DMS_DRIVER_ALERT CRITICAL`() {
        val phone = Detection(3, "Phone", 0.91f, 330f, 190f, 440f, 320f)

        val findings = VisionScenario.DMS.evaluate(listOf(phone), 640, 480)

        assertEquals(1, findings.size)
        val finding = findings.single()
        assertEquals("DMS_DRIVER_ALERT", finding.eventType)
        assertEquals("CRITICAL", finding.severity)
        assertEquals("Phone", finding.detection.label)
        assertEquals(0.91f, finding.confidence!!, 1e-5f)
        assertNull(finding.distanceM)
    }

    @Test
    fun `DMS 检出 Cigarette 判定 HIGH`() {
        val cigarette = Detection(2, "Cigarette", 0.75f, 80f, 80f, 220f, 200f)

        val findings = VisionScenario.DMS.evaluate(listOf(cigarette), 640, 480)

        assertEquals(1, findings.size)
        assertEquals("DMS_DRIVER_ALERT", findings.single().eventType)
        assertEquals("HIGH", findings.single().severity)
    }

    @Test
    fun `DMS 检出 Closed Eye 判定 HIGH 而 Open Eye 加安全带无告警`() {
        val closed = Detection(1, "Closed Eye", 0.85f, 300f, 150f, 340f, 175f)
        val open = Detection(0, "Open Eye", 0.8f, 300f, 150f, 340f, 175f)
        val seatbelt = Detection(4, "Seatbelt", 0.9f, 200f, 200f, 420f, 400f)

        val findings = VisionScenario.DMS.evaluate(listOf(closed, open, seatbelt), 640, 480)
        assertEquals(1, findings.size)
        assertEquals("HIGH", findings.single().severity)
        assertEquals("Closed Eye", findings.single().detection.label)

        assertTrue(VisionScenario.DMS.evaluate(listOf(open, seatbelt), 640, 480).isEmpty())
    }

    @Test
    fun `DMS 有眼部检测但未检出安全带判定 DMS_DRIVER_ALERT HIGH`() {
        val openEye = Detection(0, "Open Eye", 0.85f, 300f, 150f, 340f, 175f)

        val findings = VisionScenario.DMS.evaluate(listOf(openEye), 640, 480)

        assertEquals(1, findings.size)
        val finding = findings.single()
        assertEquals("DMS_DRIVER_ALERT", finding.eventType)
        assertEquals("HIGH", finding.severity)
        assertEquals("Seatbelt", finding.detection.label)
        assertNull(finding.confidence)
        assertNull(finding.bbox)
    }

    @Test
    fun `DMS 无任何检测时不误报未系安全带`() {
        assertTrue(VisionScenario.DMS.evaluate(emptyList(), 640, 480).isEmpty())
    }

    @Test
    fun `DMS 同时命中多条违规时按 Phone 闭眼 香烟 安全带优先级只取最高`() {
        val closed = Detection(1, "Closed Eye", 0.85f, 300f, 150f, 340f, 175f)
        val phone = Detection(3, "Phone", 0.8f, 330f, 190f, 440f, 320f)
        val cigarette = Detection(2, "Cigarette", 0.7f, 80f, 80f, 220f, 200f)

        val findings = VisionScenario.DMS.evaluate(listOf(closed, phone, cigarette), 640, 480)

        assertEquals(1, findings.size)
        assertEquals("CRITICAL", findings.single().severity)
        assertEquals("Phone", findings.single().detection.label)

        // 无 Phone 时 Closed Eye 优先于 Cigarette
        val noPhone = VisionScenario.DMS.evaluate(listOf(closed, cigarette), 640, 480)
        assertEquals("Closed Eye", noPhone.single().detection.label)
        assertEquals("HIGH", noPhone.single().severity)
    }
}
