package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionPipelineModelLoadingTest {
    private class FakeSession : YoloSession {
        override fun run(input: FloatArray): Array<FloatArray> = emptyArray()
        override fun close() = Unit
    }

    @Test
    fun `preload creates every model required by enabled scenarios before a frame exists`() {
        val loaded = mutableListOf<String>()
        val pipeline = VisionPipeline(
            sessionFactory = { asset ->
                loaded += asset
                FakeSession()
            },
            clock = { 0L },
        )

        pipeline.selectModelProfile(UnifiedModelRegistry.teamTwo)
        pipeline.selectScenarios(setOf(VisionScenario.ADAS, VisionScenario.DMS))

        assertEquals(
            listOf("road_user11.onnx", "road_hazard11.onnx", "fatigue_yolo11_baseline_best.onnx"),
            pipeline.preloadModels(),
        )
        assertEquals(
            listOf("road_user11.onnx", "road_hazard11.onnx", "fatigue_yolo11_baseline_best.onnx"),
            loaded,
        )
    }

    @Test
    fun `preload reports the asset and stage when session creation fails`() {
        val pipeline = VisionPipeline(
            sessionFactory = { asset ->
                if (asset == "adas9.onnx") error("unsupported model format")
                FakeSession()
            },
            clock = { 0L },
        )
        pipeline.selectScenarios(setOf(VisionScenario.ADAS))

        val failure = runCatching { pipeline.preloadModels() }.exceptionOrNull()

        assertTrue(failure is ModelLoadException)
        assertEquals("adas9.onnx", (failure as ModelLoadException).asset)
        assertTrue(failure.message!!.contains("初始化 ONNX 会话失败"))
        assertTrue(failure.message!!.contains("unsupported model format"))
    }
}
