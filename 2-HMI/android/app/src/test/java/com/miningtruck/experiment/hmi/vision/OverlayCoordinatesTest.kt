package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayCoordinatesTest {
    private fun box(x1: Float, y1: Float, x2: Float, y2: Float) = OverlayBox(
        label = "target",
        confidence = .9f,
        x1 = x1,
        y1 = y1,
        x2 = x2,
        y2 = y2,
        highlighted = false,
    )

    @Test
    fun rearCameraKeepsRawHorizontalCoordinates() {
        val result = projectOverlayBox(box(100f, 50f, 300f, 200f), 640, 480, 1280f, 960f, false)
        assertEquals(200f, result.left, 0.001f)
        assertEquals(100f, result.top, 0.001f)
        assertEquals(600f, result.right, 0.001f)
        assertEquals(400f, result.bottom, 0.001f)
    }

    @Test
    fun frontCameraReflectsHorizontalCoordinatesOnly() {
        val result = projectOverlayBox(box(100f, 50f, 300f, 200f), 640, 480, 1280f, 960f, true)
        assertEquals(680f, result.left, 0.001f)
        assertEquals(100f, result.top, 0.001f)
        assertEquals(1080f, result.right, 0.001f)
        assertEquals(400f, result.bottom, 0.001f)
    }

    @Test
    fun frontMirrorMovesLeftEdgeToRightEdge() {
        val result = projectOverlayBox(box(0f, 0f, 100f, 100f), 640, 480, 1280f, 960f, true)
        assertEquals(1080f, result.left, 0.001f)
        assertEquals(0f, result.top, 0.001f)
        assertEquals(1280f, result.right, 0.001f)
        assertEquals(200f, result.bottom, 0.001f)
    }

    @Test
    fun reversedAndOutOfBoundsCoordinatesAreNormalizedAndClamped() {
        val result = projectOverlayBox(box(700f, 500f, -20f, -10f), 640, 480, 640f, 480f, false)
        assertEquals(0f, result.left, 0.001f)
        assertEquals(0f, result.top, 0.001f)
        assertEquals(640f, result.right, 0.001f)
        assertEquals(480f, result.bottom, 0.001f)
    }

    @Test
    fun sampleAndTwinUseIdentityWhenMirrorIsFalse() {
        val result = projectOverlayBox(box(192f, 168f, 320f, 432f), 640, 480, 1280f, 960f, false)
        assertEquals(384f, result.left, 0.001f)
        assertEquals(336f, result.top, 0.001f)
        assertEquals(640f, result.right, 0.001f)
        assertEquals(864f, result.bottom, 0.001f)
    }
}
