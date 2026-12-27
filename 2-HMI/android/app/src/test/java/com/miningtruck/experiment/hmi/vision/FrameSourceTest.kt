package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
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
    fun `样本帧源通过加载器解码 标记 sample 并逐帧递增帧号`() {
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

        source.nextSample()
        val frame3 = source.pollFrame()!!
        assertEquals(2, frame3.image.pixels[0])
        assertEquals("sample-helmet-2-2", frame3.frameId)
    }

    @Test
    fun `摄像头帧源只返回尚未消费的最新帧`() {
        val source = CameraFrameSource()
        assertNull(source.pollFrame())
        source.submit(tinyImage(11))
        source.submit(tinyImage(22)) // 覆盖旧帧（KEEP_ONLY_LATEST 语义）

        val frame = source.pollFrame()!!
        assertEquals("camera", frame.frameSource)
        assertEquals(22, frame.image.pixels[0])
        assertTrue(frame.frameId!!.startsWith("camera-"))
        assertNull(source.pollFrame())
    }

    @Test
    fun `双路虚拟帧队列按 road 优先消费`() {
        val source = VirtualDualFrameSource()
        source.submitFrame(VirtualLane.CAB, VisionFrame(tinyImage(2), "camera", "cab-1"))
        source.submitFrame(VirtualLane.ROAD, VisionFrame(tinyImage(1), "camera", "road-1"))

        val first = source.pollFrame()!!
        assertEquals("road-1", first.frameId)
        val second = source.pollFrame()!!
        assertEquals("cab-1", second.frameId)
        assertNull(source.pollFrame())
    }
}
