package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionDebouncerTest {
    private fun debouncer(confirm: Int = 3, cooldown: Long = 3000L) =
        VisionDebouncer(confirmFrames = confirm, cooldownMs = cooldown)

    @Test
    fun `连续命中达到 confirm_frames 才生成事件且 occurred_at 取这一段第一帧时刻`() {
        val debouncer = debouncer(confirm = 3)

        assertNull(debouncer.onFrame(hit = true, nowMs = 1_000L))
        assertFalse(debouncer.isConfirmed)
        assertNull(debouncer.onFrame(hit = true, nowMs = 1_100L))

        val emitted = debouncer.onFrame(hit = true, nowMs = 1_200L)
        assertNotNull(emitted)
        assertEquals(1_000L, emitted!!.occurredAtMs)
        assertEquals(3, emitted.confirmFrames)
        assertEquals(3_000L, emitted.cooldownMs)
        assertEquals(0, emitted.suppressedCount)
        assertTrue(debouncer.isConfirmed)
    }

    @Test
    fun `命中中断后重新累计连续帧`() {
        val debouncer = debouncer(confirm = 3)
        debouncer.onFrame(hit = true, nowMs = 1_000L)
        debouncer.onFrame(hit = true, nowMs = 1_100L)
        assertNull(debouncer.onFrame(hit = false, nowMs = 1_200L)) // 断帧清零
        assertNull(debouncer.onFrame(hit = true, nowMs = 1_400L))
        assertNull(debouncer.onFrame(hit = true, nowMs = 1_500L))

        val emitted = debouncer.onFrame(hit = true, nowMs = 1_600L)
        assertEquals(1_400L, emitted!!.occurredAtMs)
        assertEquals(0, emitted.suppressedCount)
    }

    @Test
    fun `冷却期内的重复检出被抑制并计数 冷却结束后再次确认生成新事件`() {
        val debouncer = debouncer(confirm = 3, cooldown = 3000L)
        repeat(3) { i -> debouncer.onFrame(hit = true, nowMs = 1_000L + i * 100L) }
        assertTrue(debouncer.isConfirmed)

        // 冷却期内命中：抑制并计数，不产生事件
        assertNull(debouncer.onFrame(hit = true, nowMs = 1_400L))
        assertNull(debouncer.onFrame(hit = true, nowMs = 1_500L))
        assertEquals(2, debouncer.suppressedCount)

        // 冷却结束（1_200 + 3_000 = 4_200）：重新需要连续 3 帧确认
        assertNull(debouncer.onFrame(hit = true, nowMs = 4_300L))
        assertNull(debouncer.onFrame(hit = true, nowMs = 4_400L))
        val next = debouncer.onFrame(hit = true, nowMs = 4_500L)
        assertNotNull(next)
        assertEquals(4_300L, next!!.occurredAtMs)
        assertEquals(2, next.suppressedCount)
        assertEquals(0, debouncer.suppressedCount)
    }

    @Test
    fun `冷却窗口恰好结束的帧不被抑制`() {
        val debouncer = debouncer(confirm = 2, cooldown = 1_000L)
        debouncer.onFrame(hit = true, nowMs = 500L)
        val first = debouncer.onFrame(hit = true, nowMs = 600L)
        assertEquals(500L, first!!.occurredAtMs)

        // 600 + 1000 = 1600 恰好到冷却结束；1600 这帧不再被抑制，可重新累计
        assertNull(debouncer.onFrame(hit = true, nowMs = 1_500L)) // 抑制
        assertEquals(1, debouncer.suppressedCount)
        assertNull(debouncer.onFrame(hit = true, nowMs = 1_600L)) // 冷却结束，连续第 1 帧
        val second = debouncer.onFrame(hit = true, nowMs = 1_700L)
        assertEquals(1_600L, second!!.occurredAtMs)
        assertEquals(1, second.suppressedCount)
    }

    @Test
    fun `单帧确认时立即生成事件`() {
        val debouncer = debouncer(confirm = 1, cooldown = 0L)
        val emitted = debouncer.onFrame(hit = true, nowMs = 42L)
        assertEquals(42L, emitted!!.occurredAtMs)
        assertEquals(1, emitted.confirmFrames)
    }

    @Test
    fun `reset 清空连续帧 冷却与抑制计数`() {
        val debouncer = debouncer(confirm = 3, cooldown = 5_000L)
        repeat(3) { i -> debouncer.onFrame(hit = true, nowMs = 1_000L + i) }
        debouncer.onFrame(hit = true, nowMs = 1_100L)
        assertEquals(1, debouncer.suppressedCount)

        debouncer.reset()

        assertFalse(debouncer.isConfirmed)
        assertEquals(0, debouncer.suppressedCount)
        // 重置后可立即重新确认，不受旧冷却窗口限制
        assertNull(debouncer.onFrame(hit = true, nowMs = 1_200L))
        assertNull(debouncer.onFrame(hit = true, nowMs = 1_300L))
        val emitted = debouncer.onFrame(hit = true, nowMs = 1_400L)
        assertEquals(1_200L, emitted!!.occurredAtMs)
    }
}
