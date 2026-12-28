package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraScenarioBindingTest {
    @Test
    fun `显式朝向绑定所选镜头 不因场景变化而回退`() {
        val actual = mutableListOf<CameraFacing>()
        for (facing in CameraFacing.entries) {
            assertTrue(bindRequestedCamera(facing, { true }, actual::add))
        }
        assertEquals(listOf(CameraFacing.FRONT, CameraFacing.REAR), actual)
    }

    @Test
    fun `请求镜头缺失时直接失败且不会绑定另一枚镜头`() {
        val actual = mutableListOf<CameraFacing>()
        assertTrue(bindRequestedCamera(CameraFacing.FRONT, { it == CameraFacing.FRONT }, actual::add))
        assertFalse(bindRequestedCamera(CameraFacing.REAR, { it == CameraFacing.FRONT }, actual::add))
        assertFalse(bindRequestedCamera(CameraFacing.FRONT, { false }, actual::add))
        assertEquals(listOf(CameraFacing.FRONT), actual)
    }
}
