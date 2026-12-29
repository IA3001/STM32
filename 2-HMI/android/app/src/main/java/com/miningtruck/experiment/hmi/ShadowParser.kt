package com.miningtruck.experiment.hmi

import com.huaweicloud.sdk.iotda.v5.model.ShowDeviceShadowResponse

internal enum class ActuatorMode {
    IDLE,
    LOAD,
    DUMP,
    ALARM,
}

internal data class VehicleTelemetry(
    val deviceId: String,
    val sampledAt: String?,
    val tempC: Double?,
    val humiPct: Int?,
    val lightPct: Int,
    val ambientOn: Boolean,
    val motorArmed: Boolean,
    val speedPct: Int,
    val fanPct: Int,
    val actuatorMode: ActuatorMode,
    val safetyHold: Boolean,
    val lampMask: Int,
    val buzzerEnabled: Boolean? = null,
    val buzzerActive: Boolean? = null,
    val buzzerAlarmActive: Boolean? = null,
    val managedDrive: Boolean = false,
)

internal object ShadowParser {
    private const val SERVICE_ID = "SmartCockpit"
    private val ACTUATOR_MODES = ActuatorMode.entries.map { it.name }.toSet()

    fun parse(response: ShowDeviceShadowResponse, deviceId: String): VehicleTelemetry? {
        if (response.deviceId != deviceId) return null
        val reported = response.shadow.orEmpty()
            .firstOrNull { it.serviceId == SERVICE_ID }?.reported ?: return null
        val properties = reported.properties as? Map<*, *> ?: return null

        val lightPct = properties["LightPct"].integerIn(0..100) ?: return null
        val ambientOn = properties["AmbientOn"].booleanOrNull() ?: return null
        val motorArmed = properties["MotorArmed"].booleanOrNull() ?: return null
        val speedPct = properties["SpeedPct"].integerIn(-100..100) ?: return null
        val fanPct = properties["FanPct"].integerIn(0..100) ?: return null
        val actuatorMode = properties["ActuatorMode"].stringOrNull()
            ?.takeIf { it in ACTUATOR_MODES }
            ?.let { ActuatorMode.valueOf(it) } ?: return null
        val safetyHold = properties["SafetyHold"].booleanOrNull() ?: return null
        val lampMask = properties["LampMask"].integerIn(0..31) ?: return null

        val tempC = properties["Temp"]?.let { value ->
            value.decimalOrNull() ?: return null
        }?.also { if (!it.isFinite() || it !in -20.0..80.0) return null }
        val humiPct = properties["Humi"]?.let { value ->
            value.integerOrNull() ?: return null
        }?.also { if (it !in 0..100) return null }
        val sampledAt = reported.eventTime?.takeIf { it.isNotBlank() }

        return VehicleTelemetry(
            deviceId = deviceId,
            sampledAt = sampledAt,
            tempC = tempC,
            humiPct = humiPct,
            lightPct = lightPct,
            ambientOn = ambientOn,
            motorArmed = motorArmed,
            speedPct = speedPct,
            fanPct = fanPct,
            actuatorMode = actuatorMode,
            safetyHold = safetyHold,
            lampMask = lampMask,
            buzzerEnabled = properties["BuzzerEnabled"].booleanOrNull(),
            buzzerActive = properties["BuzzerActive"].booleanOrNull(),
            buzzerAlarmActive = properties["BuzzerAlarmActive"].booleanOrNull(),
            managedDrive = properties.containsKey("DriveBootEpoch"),
        )
    }

    private fun Any?.booleanOrNull(): Boolean? = when (this) {
        is Boolean -> this
        else -> null
    }

    private fun Any?.stringOrNull(): String? = this as? String

    private fun Any?.decimalOrNull(): Double? = when (this) {
        is Number -> toDouble()
        is String -> trim().toDoubleOrNull()
        else -> null
    }

    private fun Any?.integerOrNull(): Int? = when (this) {
        is Number -> toDouble().toIntStrictOrNull()
        is String -> trim().toDoubleOrNull()?.toIntStrictOrNull()
        else -> null
    }

    private fun Double.toIntStrictOrNull(): Int? =
        takeIf { isFinite() && this % 1.0 == 0.0 }?.toInt()

    private fun Any?.integerIn(range: IntRange): Int? =
        integerOrNull()?.takeIf { it in range }
}
