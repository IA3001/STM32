package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRegistryTest {
    @Test
    fun `production profile uses one explicit baseline format for all capabilities`() {
        val profile = UnifiedModelRegistry.production
        assertEquals("ONNX", profile.format)
        assertEquals("[1,3,320,320]", profile.inputShape)
        assertEquals("[1,4+C,N]", profile.outputShape)
        assertTrue(profile.preprocessing.contains("RGB"))
        assertEquals("helmet3_trained.onnx", profile.assetFor(VisionScenario.HELMET))
        assertEquals("adas9.onnx", profile.assetFor(VisionScenario.ADAS))
        assertEquals("dms6_best.onnx", profile.assetFor(VisionScenario.DMS))
        assertTrue(UnifiedModelRegistry.validateScenarioAssets().isEmpty())
    }

    @Test
    fun `team two profile exposes trained helmet road user road hazard and fatigue assets`() {
        val profile = UnifiedModelRegistry.teamTwo
        assertEquals("helmet11.onnx", profile.modelsFor(VisionScenario.HELMET).single().asset)
        assertEquals(
            listOf("road_user11.onnx", "road_hazard11.onnx"),
            profile.modelsFor(VisionScenario.ADAS).map { it.asset },
        )
        assertEquals("fatigue_yolo11_baseline_best.onnx", profile.modelsFor(VisionScenario.DMS).single().asset)
    }
}
