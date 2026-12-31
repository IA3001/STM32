package com.miningtruck.experiment.hmi

import androidx.annotation.StringRes
import com.huaweicloud.sdk.iotda.v5.model.CreateCommandResponse

internal enum class VehicleCommandKind {
    AmbientStrip,
    CarEnable,
    VehicleMotion,
    ActuatorAction,
    BuzzerControl,
    EdgePolicy,
}

internal sealed interface VehicleCommand {
    val kind: VehicleCommandKind
    val paras: Map<String, Any>

    fun payload(): Map<String, Any> = mapOf(
        "service_id" to SERVICE_ID,
        "command_name" to kind.name,
        "paras" to paras,
    )

    data class AmbientStrip(val on: Boolean) : VehicleCommand {
        override val kind = VehicleCommandKind.AmbientStrip
        override val paras: Map<String, Any> = mapOf("on" to on)
    }

    data class CarEnable(val armed: Boolean) : VehicleCommand {
        override val kind = VehicleCommandKind.CarEnable
        override val paras: Map<String, Any> = mapOf("armed" to armed)
    }

    data class VehicleMotion(
        val throttle: Int,
        val steer: Int,
        val durationMs: Int? = null,
    ) : VehicleCommand {
        override val kind = VehicleCommandKind.VehicleMotion
        override val paras: Map<String, Any> = buildMap {
            put("throttle", throttle)
            put("steer", steer)
            durationMs?.let { put("duration_ms", it) }
        }

        init {
            require(throttle in -100..100) { "throttle 超出 -100..100" }
            require(steer in -100..100) { "steer 超出 -100..100" }
            require(durationMs == null || durationMs in 100..2000) { "duration_ms 超出 100..2000" }
        }
    }

    data class ActuatorAction(
        val mode: ActuatorMode,
        val alarm: Boolean,
    ) : VehicleCommand {
        override val kind = VehicleCommandKind.ActuatorAction
        override val paras: Map<String, Any> = mapOf("mode" to mode.name, "alarm" to alarm)
    }

    data class BuzzerControl(val enabled: Boolean) : VehicleCommand {
        override val kind = VehicleCommandKind.BuzzerControl
        override val paras: Map<String, Any> = mapOf("enabled" to enabled)
    }

    data class EdgePolicy(
        val autoHeadlight: Boolean,
        val autoFan: Boolean,
        val speedLimitPct: Int,
    ) : VehicleCommand {
        override val kind = VehicleCommandKind.EdgePolicy
        override val paras: Map<String, Any> = mapOf(
            "auto_headlight" to autoHeadlight,
            "auto_fan" to autoFan,
            "speed_limit_pct" to speedLimitPct,
        )

        init {
            require(speedLimitPct in 20..100) { "speed_limit_pct 超出 20..100" }
        }
    }

    private companion object {
        const val SERVICE_ID = "SmartCockpit"
    }
}

@StringRes
internal fun commandReadbackForSample(command: VehicleCommand, reading: VehicleTelemetry): Int {
    val matches = when (command) {
        is VehicleCommand.CarEnable -> if (command.armed) {
            reading.motorArmed && !reading.safetyHold
        } else {
            !reading.motorArmed && reading.speedPct == 0
        }
        is VehicleCommand.VehicleMotion -> when {
            reading.safetyHold || !reading.motorArmed -> false
            command.throttle == 0 -> reading.speedPct == 0
            reading.speedPct == 0 -> return R.string.command_readback_motion_not_observed
            else -> (reading.speedPct > 0) == (command.throttle > 0)
        }
        is VehicleCommand.ActuatorAction -> {
            val hold = command.mode == ActuatorMode.ALARM
            val modeMatches = reading.actuatorMode == command.mode && reading.safetyHold == hold
            if (!modeMatches) return R.string.command_readback_mismatch
            if (command.mode == ActuatorMode.IDLE || hold) {
                val alarm = reading.buzzerAlarmActive ?: return R.string.command_readback_unavailable
                val active = reading.buzzerActive ?: return R.string.command_readback_unavailable
                val manual = reading.buzzerEnabled ?: return R.string.command_readback_unavailable
                if (command.alarm) {
                    alarm && active && !reading.motorArmed && reading.speedPct == 0
                } else {
                    !alarm && !active && !manual
                }
            } else {
                reading.buzzerAlarmActive != true
            }
        }
        is VehicleCommand.BuzzerControl -> {
            val enabled = reading.buzzerEnabled ?: return R.string.command_readback_unavailable
            if (!command.enabled && reading.safetyHold && reading.buzzerAlarmActive == true) {
                val active = reading.buzzerActive ?: return R.string.command_readback_unavailable
                !enabled && !active
            } else {
                enabled == command.enabled
            }
        }
        else -> true
    }
    return if (matches) R.string.command_readback_confirmed else R.string.command_readback_mismatch
}

internal sealed interface CommandReceipt {
    data object Confirmed : CommandReceipt
    data class Rejected(val resultCode: Int) : CommandReceipt
    data object Offline : CommandReceipt
    data object Timeout : CommandReceipt
    data object Unconfirmed : CommandReceipt
}

internal object CommandReceipts {
    private const val TIMEOUT_CODE = "IOTDA.014111"
    private val OFFLINE_CODES = setOf("IOTDA.014016", "IOTDA.014112")

    fun judge(command: VehicleCommand, response: CreateCommandResponse): CommandReceipt {
        val errorCode = response.errorCode?.trim().orEmpty()
        if (errorCode.isNotEmpty()) return when (errorCode) {
            TIMEOUT_CODE -> CommandReceipt.Timeout
            in OFFLINE_CODES -> CommandReceipt.Offline
            else -> CommandReceipt.Unconfirmed
        }
        val receipt = response.response as? Map<*, *> ?: return CommandReceipt.Unconfirmed
        val code = receipt["result_code"] as? Int ?: return CommandReceipt.Unconfirmed
        if (code != 0) return CommandReceipt.Rejected(code)
        return if (receipt["paras"] == command.paras) CommandReceipt.Confirmed else CommandReceipt.Unconfirmed
    }
}
