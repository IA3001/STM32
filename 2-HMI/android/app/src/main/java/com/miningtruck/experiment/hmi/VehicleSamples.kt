package com.miningtruck.experiment.hmi

internal val sampleTelemetry = listOf(
    VehicleTelemetry(
        deviceId = "demo-truck-01",
        sampledAt = "2026-01-01T08:00:00Z",
        tempC = 23.4,
        humiPct = 56,
        lightPct = 62,
        ambientOn = true,
        motorArmed = false,
        speedPct = 0,
        fanPct = 0,
        actuatorMode = ActuatorMode.IDLE,
        safetyHold = false,
        lampMask = 2,
    ),
    VehicleTelemetry(
        deviceId = "demo-truck-01",
        sampledAt = "2026-01-01T08:00:30Z",
        tempC = 24.1,
        humiPct = 54,
        lightPct = 18,
        ambientOn = true,
        motorArmed = true,
        speedPct = 40,
        fanPct = 0,
        actuatorMode = ActuatorMode.LOAD,
        safetyHold = false,
        lampMask = 21,
    ),
)
