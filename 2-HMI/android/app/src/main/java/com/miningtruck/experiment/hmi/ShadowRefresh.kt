package com.miningtruck.experiment.hmi

import androidx.annotation.StringRes

internal enum class ShadowRefreshInterval(val seconds: Int) {
    OFF(0),
    ONE_SECOND(1),
    FIVE_SECONDS(5),
    FIFTEEN_SECONDS(15),
    THIRTY_SECONDS(30),
    SIXTY_SECONDS(60),
}

internal class ShadowRefreshPreference(private val storage: KeyValueStore) {
    fun load(): ShadowRefreshInterval {
        val savedSeconds = storage.getString(KEY)?.toIntOrNull()
        return ShadowRefreshInterval.entries.firstOrNull { it.seconds == savedSeconds }
            ?: ShadowRefreshInterval.FIFTEEN_SECONDS
    }

    fun save(interval: ShadowRefreshInterval) = storage.putStrings(mapOf(KEY to interval.seconds.toString()))

    private companion object {
        const val KEY = "shadow_refresh_seconds"
    }
}

internal data class ShadowRefreshState(
    val generation: Int = 0,
    val configured: Boolean = false,
    val requestGeneration: Int? = null,
    val reading: VehicleTelemetry? = null,
    @get:StringRes val status: Int = R.string.not_configured,
    val httpStatus: Int? = null,
    val finishedAt: Long? = null,
) {
    val querying: Boolean get() = requestGeneration != null
    val canRefresh: Boolean get() = configured && !querying
    val needsInitialRefresh: Boolean get() = canRefresh && finishedAt == null

    fun configure(generation: Int, configured: Boolean) = ShadowRefreshState(
        generation = generation,
        configured = configured,
        requestGeneration = requestGeneration,
        status = if (configured) R.string.cloud_loading else R.string.not_configured,
    )

    fun start(): ShadowRefreshState =
        if (canRefresh) copy(requestGeneration = generation, status = R.string.cloud_loading, httpStatus = null)
        else this

    fun finish(result: GatewayResult<VehicleTelemetry?>?, now: Long): ShadowRefreshState {
        if (!querying) return this
        val idle = copy(requestGeneration = null)
        if (requestGeneration != generation || result == null) return idle
        val finished = idle.copy(finishedAt = now)
        return when (result) {
            is GatewayResult.Success -> finished.accept(result.value)
            is GatewayResult.HttpError -> finished.copy(
                httpStatus = result.httpStatus,
                status = when (result.httpStatus) {
                    400 -> R.string.cloud_shadow_config_error
                    401, 403 -> R.string.cloud_auth_error
                    404 -> R.string.cloud_device_not_found
                    else -> R.string.cloud_request_error
                },
            )
            is GatewayResult.TransportError -> finished.copy(status = R.string.cloud_request_error)
        }
    }

    fun withCommandReadback(incoming: VehicleTelemetry): ShadowRefreshState =
        if (isNewReading(incoming)) copy(reading = incoming) else this

    fun automaticDeadline(interval: ShadowRefreshInterval, overviewInForeground: Boolean): Long? {
        if (!canRefresh || !overviewInForeground || interval == ShadowRefreshInterval.OFF) return null
        if (httpStatus in setOf(400, 401, 403, 404)) return null
        return (finishedAt ?: return null) + interval.seconds * 1_000L
    }

    private fun accept(incoming: VehicleTelemetry?): ShadowRefreshState {
        if (incoming == null) return copy(status = R.string.cloud_no_reading)
        if (!isNewReading(incoming)) return copy(status = R.string.cloud_stale)
        return copy(reading = incoming, status = R.string.cloud_connected)
    }

    private fun isNewReading(incoming: VehicleTelemetry): Boolean {
        if (reading == null) return true
        val previousTime = shadowTime(reading.sampledAt)
        val incomingTime = shadowTime(incoming.sampledAt) ?: return false
        return previousTime == null || incomingTime > previousTime
    }
}
