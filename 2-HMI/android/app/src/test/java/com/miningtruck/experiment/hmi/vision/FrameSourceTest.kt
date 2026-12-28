package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameSourceTest {
    private fun tinyImage(marker: Int) = RawImage(1, 1, intArrayOf(marker))

    @Test
    fun `样本回放按场景提供样本 切换场景重置序号 帧号带场景前缀`() {
        val playback = SamplePlayback()
        playback.selectScenario(VisionScenario.HELMET)

        val first = playback.nextFrame()
        val second = playback.nextFrame()
        assertEquals("samples/synthetic_helmet_bare_head.jpg", first!!.first.assetPath)
        assertEquals("samples/synthetic_helmet_bare_head.jpg", second!!.first.assetPath)
        assertEquals("sample-helmet-1-0", first.second)
        assertEquals("sample-helmet-1-1", second.second)

        playback.advance()
        val third = playback.nextFrame()
        assertEquals("samples/synthetic_helmet_worn.jpg", third!!.first.assetPath)
        assertEquals("sample-helmet-2-2", third.second)

        playback.advance()
        assertEquals("samples/07-helmet.png", playback.current()!!.assetPath)
        repeat(5) { playback.advance() }
        assertEquals("samples/synthetic_helmet_bare_head.jpg", playback.current()!!.assetPath)

        playback.selectScenario(VisionScenario.DMS)
        val dms = playback.nextFrame()
        assertEquals(VisionScenario.DMS, playback.currentScenario)
        assertEquals("samples/synthetic_dms_closed_eye.jpg", dms!!.first.assetPath)
        // 切换场景重置样本序号，但帧序号全局递增以保证帧号唯一
        assertEquals("sample-dms-1-3", dms.second)
    }

    @Test
    fun `样本回放每个场景至少有一张样本`() {
        VisionScenario.entries.forEach { scenario ->
            val playback = SamplePlayback()
            playback.selectScenario(scenario)
            assertTrue("场景 $scenario 应有样本", playback.current() != null)
        }
    }

    @Test
    fun `样本帧源通过加载器解码 标记 sample 且不伪造模式和朝向`() {
        val playback = SamplePlayback()
        val source = SampleFrameSource(playback, loader = { sample ->
            if (sample.assetPath.endsWith("synthetic_helmet_bare_head.jpg")) tinyImage(1) else tinyImage(2)
        })
        source.selectScenario(VisionScenario.HELMET)

        val frame1 = source.pollFrame()!!
        val frame2 = source.pollFrame()!!
        assertEquals("sample", frame1.frameSource)
        assertEquals(1, frame1.image.pixels[0])
        assertEquals("sample-helmet-1-0", frame1.frameId)
        assertEquals("sample-helmet-1-1", frame2.frameId)
        assertNull(frame1.sceneMode)
        assertNull(frame1.cameraFacing)

        source.nextSample()
        val frame3 = source.pollFrame()!!
        assertEquals(2, frame3.image.pixels[0])
        assertEquals("sample-helmet-2-2", frame3.frameId)
    }

    @Test
    fun `摄像头帧源只返回尚未消费的最新帧 并携带现实模式和所选手向`() {
        val source = CameraFrameSource("rear")
        assertNull(source.pollFrame())
        source.submit(tinyImage(11))
        source.submit(tinyImage(22)) // 覆盖旧帧（KEEP_ONLY_LATEST 语义）

        val frame = source.pollFrame()!!
        assertEquals("camera", frame.frameSource)
        assertEquals("reality", frame.sceneMode)
        assertEquals("rear", frame.cameraFacing)
        assertEquals(22, frame.image.pixels[0])
        assertTrue(frame.frameId!!.startsWith("camera-"))
        assertNull(source.pollFrame())
    }

    @Test
    fun `摄像头帧源超时后恢复开启新流并拒绝旧 epoch 帧`() {
        var now = 10_000L
        val source = CameraFrameSource("front") { now }
        source.submit(tinyImage(1))
        val first = source.pollFrame()!!
        assertTrue(source.isStreaming(first.streamEpoch))
        now += 1_250
        assertFalse(source.isStreaming(first.streamEpoch))
        source.submit(tinyImage(2))
        val resumed = source.pollFrame()!!
        assertTrue(source.isStreaming(resumed.streamEpoch))
        assertFalse(source.isStreaming(first.streamEpoch))
        assertEquals("front", resumed.cameraFacing)
    }

    @Test
    fun `双路虚拟帧只消费当前选择的车道 并标记 twin 和对应朝向`() {
        var now = 10_000L
        val source = VirtualDualFrameSource(frameTimeoutMs = 2_000L, elapsedMs = { now })
        source.selectLane(VirtualLane.ROAD)
        source.submitFrame(VirtualLane.CAB, VisionFrame(tinyImage(2), "camera", "cab-1"))
        source.submitFrame(VirtualLane.ROAD, VisionFrame(tinyImage(1), "camera", "road-1"))

        val road = source.pollFrame()!!
        assertEquals("road-1", road.frameId)
        assertEquals("twin", road.frameSource)
        assertEquals("twin", road.sceneMode)
        assertEquals("rear", road.cameraFacing)
        assertEquals("twin/road", road.sourceKey)
        assertNull(source.pollFrame()) // 不得静默回退到另一条车道

        source.selectLane(VirtualLane.CAB)
        assertNull(source.pollFrame())
        now += 100L
        source.submitFrame(VirtualLane.CAB, VisionFrame(tinyImage(3), "camera", "cab-2"))
        val cab = source.pollFrame()!!
        assertEquals("cab-2", cab.frameId)
        assertEquals("front", cab.cameraFacing)
        assertEquals("twin/cab", cab.sourceKey)
    }

    @Test
    fun `双路虚拟帧超过超时视为断开 恢复后新 epoch 并丢弃旧队列`() {
        var now = 10_000L
        val source = VirtualDualFrameSource(frameTimeoutMs = 2_000L, elapsedMs = { now })
        source.selectLane(VirtualLane.ROAD)
        source.submitFrame(VirtualLane.ROAD, VisionFrame(tinyImage(1), "twin", "road-1"))
        val first = source.pollFrame()!!
        val firstEpoch = first.streamEpoch
        assertTrue(source.isStreaming(VirtualLane.ROAD, firstEpoch))

        now += 2_100L
        assertFalse(source.isStreaming(VirtualLane.ROAD))

        source.submitFrame(VirtualLane.ROAD, VisionFrame(tinyImage(2), "twin", "road-2"))
        val resumed = source.pollFrame()!!
        assertTrue(resumed.streamEpoch != firstEpoch)
        assertTrue(source.isStreaming(VirtualLane.ROAD, resumed.streamEpoch))
        assertFalse(source.isStreaming(VirtualLane.ROAD, firstEpoch))

        // 排队中的旧帧在恢复时被清空，不混入新流。
        source.submitFrame(VirtualLane.ROAD, VisionFrame(tinyImage(3), "twin", "road-3"))
        source.submitFrame(VirtualLane.ROAD, VisionFrame(tinyImage(4), "twin", "road-4"))
        source.selectLane(VirtualLane.CAB)
        source.selectLane(VirtualLane.ROAD)
        assertNull(source.pollFrame())
        assertFalse(source.isStreaming(VirtualLane.ROAD))
    }

    @Test
    fun `切换孪生车道时清空旧队列与流状态`() {
        var now = 10_000L
        val source = VirtualDualFrameSource(frameTimeoutMs = 2_000L, elapsedMs = { now })
        source.selectLane(VirtualLane.ROAD)
        source.submitFrame(VirtualLane.ROAD, VisionFrame(tinyImage(1), "twin", "road-1"))
        source.selectLane(VirtualLane.CAB)
        assertNull(source.pollFrame())
        assertFalse(source.isStreaming(VirtualLane.ROAD))
        now += 50L
        source.submitFrame(VirtualLane.CAB, VisionFrame(tinyImage(2), "twin", "cab-1"))
        val frame = source.pollFrame()!!
        assertEquals("cab-1", frame.frameId)
        assertTrue(source.isStreaming(VirtualLane.CAB, frame.streamEpoch))
    }
}
