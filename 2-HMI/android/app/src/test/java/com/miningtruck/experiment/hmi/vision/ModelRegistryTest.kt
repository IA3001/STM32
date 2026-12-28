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
}
