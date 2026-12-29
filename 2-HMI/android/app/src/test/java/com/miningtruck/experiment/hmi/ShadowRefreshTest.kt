package com.miningtruck.experiment.hmi

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadowRefreshTest {
    private val reading = sampleTelemetry.first().copy(sampledAt = "20261226T120000Z")
    private val configured = ShadowRefreshState().configure(generation = 1, configured = true)

    @Test
    fun intervalDefaultsToFifteenSecondsAndEveryChoiceSurvivesReload() {
        val saved = mutableMapOf<String, String>()
        val storage = object : KeyValueStore {
            override fun getString(key: String): String? = saved[key]
            override fun putStrings(values: Map<String, String>) { saved.putAll(values) }
            override fun remove(keys: Collection<String>) { keys.forEach(saved::remove) }
        }
        val preference = ShadowRefreshPreference(storage)
        assertEquals(ShadowRefreshInterval.FIFTEEN_SECONDS, preference.load())
        for (interval in ShadowRefreshInterval.entries) {
            preference.save(interval)
            assertEquals(interval, ShadowRefreshPreference(storage).load())
        }
        saved[saved.keys.single()] = "invalid"
        assertEquals(ShadowRefreshInterval.FIFTEEN_SECONDS, preference.load())
    }

    @Test
    fun autoDeadlineUsesSelectedPeriodAndOnlyRunsOnVisibleCloudOverview() {
        val ready = configured.start().finish(GatewayResult.Success(reading), now = 10_000)
        assertEquals(11_000L, ready.automaticDeadline(ShadowRefreshInterval.ONE_SECOND, true))
        assertEquals(15_000L, ready.automaticDeadline(ShadowRefreshInterval.FIVE_SECONDS, true))
        assertEquals(25_000L, ready.automaticDeadline(ShadowRefreshInterval.FIFTEEN_SECONDS, true))
        assertEquals(40_000L, ready.automaticDeadline(ShadowRefreshInterval.THIRTY_SECONDS, true))
        assertEquals(70_000L, ready.automaticDeadline(ShadowRefreshInterval.SIXTY_SECONDS, true))
        assertNull(ready.automaticDeadline(ShadowRefreshInterval.OFF, true))
        assertNull(ready.automaticDeadline(ShadowRefreshInterval.FIVE_SECONDS, false))
        assertNull(ready.configure(2, false).automaticDeadline(ShadowRefreshInterval.FIVE_SECONDS, true))
        assertTrue(ready.start().querying)
    }

    @Test
    fun slowQueryKeepsOneSlotAcrossDeviceSwitchAndDropsTheOldReply() {
        assertTrue(configured.needsInitialRefresh)
        val running = configured.start()
        assertFalse(running.canRefresh)
        assertFalse(running.needsInitialRefresh)
        assertEquals(running, running.start())
        assertNull(running.automaticDeadline(ShadowRefreshInterval.FIVE_SECONDS, true))

        val otherDevice = running.configure(generation = 2, configured = true)
        assertFalse(otherDevice.canRefresh)
        val waiting = otherDevice.finish(GatewayResult.Success(reading), now = 40_000)
        assertNull(waiting.reading)
        assertNull(waiting.finishedAt)
        assertTrue(waiting.needsInitialRefresh)
        assertEquals(2, waiting.start().requestGeneration)
        val offline = running.configure(generation = 2, configured = false)
            .finish(GatewayResult.HttpError(401), now = 40_000)
        assertNull(offline.httpStatus)
        assertFalse(offline.needsInitialRefresh)
    }

    @Test
    fun shadowMustBeNewerToReplaceAReadingAndConfirmLampReadback() {
        val ready = configured.start().finish(GatewayResult.Success(reading), now = 10_000)
        val desired = !reading.ambientOn
        val readback = LampReadback(desired, Instant.parse("2026-12-26T12:00:01Z"), reading.sampledAt)
        for (timestamp in listOf("2026-12-26T12:00:00Z", "20261226T115959Z", null, "invalid")) {
            val stale = ready.start().finish(
                GatewayResult.Success(reading.copy(sampledAt = timestamp, ambientOn = desired)),
                now = 20_000,
            )
            assertEquals(R.string.cloud_stale, stale.status)
            assertEquals(reading, stale.reading)
            assertFalse(readback.matches(stale.reading!!))
        }
        val newer = ready.start().finish(
            GatewayResult.Success(reading.copy(sampledAt = "20261226T120002Z", ambientOn = desired)),
            now = 20_000,
        )
        assertEquals(R.string.cloud_connected, newer.status)
        assertTrue(readback.matches(newer.reading!!))
    }

    @Test
    fun commandReadbackKeepsRefreshTimingAndRejectsAnEqualOrOlderShadow() {
        val ready = configured.start().finish(GatewayResult.Success(reading), now = 10_000)
        val newer = reading.copy(sampledAt = "20261226T120002Z", speedPct = 40)
        val afterCommand = ready.withCommandReadback(newer)
        assertEquals(newer, afterCommand.reading)
        assertEquals(ready.status, afterCommand.status)
        assertEquals(15_000L, afterCommand.automaticDeadline(ShadowRefreshInterval.FIVE_SECONDS, true))
        assertEquals(afterCommand, afterCommand.withCommandReadback(reading))
        assertEquals(afterCommand, afterCommand.withCommandReadback(newer.copy(speedPct = 0)))
    }

    @Test
    fun emptyAndRetryableErrorsPreserveReadingAndWaitAFullPeriod() {
        val initial = configured.start().finish(GatewayResult.Success(null), now = 5_000)
        assertEquals(R.string.cloud_no_reading, initial.status)
        assertNull(initial.reading)
        assertEquals(10_000L, initial.automaticDeadline(ShadowRefreshInterval.FIVE_SECONDS, true))
        val ready = configured.start().finish(GatewayResult.Success(reading), now = 10_000)
        val empty = ready.start().finish(GatewayResult.Success(null), now = 20_000)
        assertEquals(R.string.cloud_no_reading, empty.status)
        assertEquals(reading, empty.reading)
        val timeout = empty.start().finish(GatewayResult.TransportError("timeout"), now = 40_000)
        assertEquals(R.string.cloud_request_error, timeout.status)
        assertEquals(reading, timeout.reading)
        assertEquals(45_000L, timeout.automaticDeadline(ShadowRefreshInterval.FIVE_SECONDS, true))
        val recovered = timeout.start().finish(
            GatewayResult.Success(reading.copy(sampledAt = "20261226T120002Z")),
            now = 45_000,
        )
        assertEquals(R.string.cloud_connected, recovered.status)
    }

    @Test
    fun authAndConfigFailuresStopAutomaticQueriesUntilSuccessfulManualRetry() {
        for (error in listOf(400, 401, 403, 404)) {
            val failed = configured.start().finish(GatewayResult.HttpError(error), now = 10_000)
            assertEquals(error, failed.httpStatus)
            assertNull(failed.automaticDeadline(ShadowRefreshInterval.FIVE_SECONDS, true))
            val recovered = failed.start().finish(GatewayResult.Success(reading), now = 20_000)
            assertNull(recovered.httpStatus)
            assertEquals(25_000L, recovered.automaticDeadline(ShadowRefreshInterval.FIVE_SECONDS, true))
        }
    }
}
