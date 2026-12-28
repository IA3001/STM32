package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayLabelTest {
    @Test
    fun `format uses raw class and rounded clamped confidence percentage`() {
        assertEquals("pedestrian 0%", formatOverlayLabel("pedestrian", 0f))
        assertEquals("Phone 88%", formatOverlayLabel("Phone", 0.876f))
        assertEquals("head 100%", formatOverlayLabel("head", 1.2f))
        assertEquals("unknown 0%", formatOverlayLabel("", Float.NaN))
    }

    @Test
    fun `label near all edges stays inside canvas`() {
        val cases = listOf(
            OverlayLabelRect(0f, 0f, 30f, 30f),
            OverlayLabelRect(70f, 0f, 100f, 30f),
            OverlayLabelRect(0f, 70f, 30f, 100f),
            OverlayLabelRect(70f, 70f, 100f, 100f),
        )
        cases.forEach { box ->
            val label = placeOverlayLabel(box, 45f, 12f, 100f, 100f)
            assertTrue(label.left >= 0f)
            assertTrue(label.top >= 0f)
            assertTrue(label.right <= 100f)
            assertTrue(label.bottom <= 100f)
        }
    }

    @Test
    fun `placement prefers a non-overlapping candidate`() {
        val box = OverlayLabelRect(30f, 40f, 70f, 80f)
        val first = placeOverlayLabel(box, 35f, 10f, 100f, 100f)
        val second = placeOverlayLabel(box, 35f, 10f, 100f, 100f, placed = listOf(first))
        assertTrue(!first.intersects(second))
        assertTrue(second.left >= 0f && second.right <= 100f)
        assertTrue(second.top >= 0f && second.bottom <= 100f)
    }

    @Test
    fun `oversized label is clamped to canvas`() {
        val label = placeOverlayLabel(OverlayLabelRect(50f, 50f, 60f, 60f), 200f, 200f, 100f, 100f)
        assertEquals(0f, label.left, 0f)
        assertEquals(0f, label.top, 0f)
        assertEquals(100f, label.right, 0f)
        assertEquals(100f, label.bottom, 0f)
    }
}
