package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraScenarioBindingTest {
    @Test
    fun dualCameraSelectsCabForDmsAndRoadForAdasAndHelmet() {
        val actual = mutableListOf<CameraFacing>()
        for (scenario in listOf(VisionScenario.ADAS, VisionScenario.DMS, VisionScenario.HELMET)) {
            assertTrue(bindScenarioCamera(scenario, { true }, actual::add))
        }
        assertEquals(listOf(CameraFacing.BACK, CameraFacing.FRONT, CameraFacing.BACK), actual)
    }

    @Test
    fun missingPreferredCameraFallsBackAndNoCameraDoesNotBind() {
        val actual = mutableListOf<CameraFacing>()
        assertTrue(bindScenarioCamera(VisionScenario.DMS, { it == CameraFacing.BACK }, actual::add))
        assertTrue(bindScenarioCamera(VisionScenario.ADAS, { it == CameraFacing.FRONT }, actual::add))
        assertFalse(bindScenarioCamera(VisionScenario.HELMET, { false }, actual::add))
        assertEquals(listOf(CameraFacing.BACK, CameraFacing.FRONT), actual)
    }
}
