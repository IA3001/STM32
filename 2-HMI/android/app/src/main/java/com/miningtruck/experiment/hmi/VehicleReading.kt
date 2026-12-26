package com.miningtruck.experiment.hmi

internal data class VehicleReading(
    val deviceId: String,
    val sampledAt: String,
    val temperatureC: Double,
    val relativeHumidityPct: Int,
)

internal val sampleReadings = listOf(
    VehicleReading(
        deviceId = "demo-truck-01",
        sampledAt = "2026-01-01T08:00:00Z",
        temperatureC = 23.4,
        relativeHumidityPct = 56,
    ),
    VehicleReading(
        deviceId = "demo-truck-01",
        sampledAt = "2026-01-01T08:00:30Z",
        temperatureC = 24.1,
        relativeHumidityPct = 54,
    ),
)
