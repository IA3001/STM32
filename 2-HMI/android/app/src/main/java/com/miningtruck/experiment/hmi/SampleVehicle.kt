package com.miningtruck.experiment.hmi

/**
 * 离线样例按契约 4.1 的车端语义模拟车辆控制。
 */
internal class SampleVehicleGateway(initial: VehicleTelemetry) : VehicleGateway {
    var telemetry: VehicleTelemetry = initial
    private var alarmMuted = false

    override fun readTelemetry(): GatewayResult<VehicleTelemetry?> = GatewayResult.Success(telemetry)

    override fun send(command: VehicleCommand): GatewayResult<CommandReceipt> {
        val next = when (command) {
            is VehicleCommand.AmbientStrip -> telemetry.copy(ambientOn = command.on)
            is VehicleCommand.CarEnable -> {
                if (command.armed && telemetry.safetyHold) {
                    return GatewayResult.Success(CommandReceipt.Rejected(resultCode = 2))
                }
                telemetry.copy(motorArmed = command.armed)
                    .let { if (!command.armed) it.copy(speedPct = 0) else it }
            }
            is VehicleCommand.VehicleMotion -> {
                if (!telemetry.motorArmed || telemetry.safetyHold) {
                    return GatewayResult.Success(CommandReceipt.Rejected(resultCode = 2))
                }
                telemetry.copy(speedPct = command.throttle.coerceIn(-100, 100))
            }
            is VehicleCommand.ActuatorAction -> {
                val alarmMode = command.mode == ActuatorMode.ALARM
                val alarmActive = command.alarm
                if (alarmActive || !alarmMode) alarmMuted = false
                telemetry.copy(
                    actuatorMode = command.mode,
                    safetyHold = alarmMode,
                    motorArmed = if (alarmMode) false else telemetry.motorArmed,
                    speedPct = if (alarmMode) 0 else telemetry.speedPct,
                    buzzerActive = (alarmActive && !alarmMuted) || telemetry.buzzerEnabled == true,
                    buzzerAlarmActive = alarmActive,
                )
            }
            is VehicleCommand.BuzzerControl -> {
                if (!command.enabled && telemetry.buzzerAlarmActive == true && telemetry.safetyHold) {
                    alarmMuted = true
                }
                telemetry = telemetry.copy(
                    buzzerEnabled = command.enabled,
                    buzzerActive = command.enabled ||
                        (telemetry.buzzerAlarmActive == true && !alarmMuted),
                )
                return GatewayResult.Success(CommandReceipt.Confirmed)
            }
            is VehicleCommand.EdgePolicy -> telemetry
        }
        telemetry = next.copy(lampMask = lampMaskFor(next))
        return GatewayResult.Success(CommandReceipt.Confirmed)
    }

    private fun lampMaskFor(telemetry: VehicleTelemetry): Int {
        var mask = telemetry.lampMask and LAMP_LOCK.inv() and LAMP_LOAD.inv() and LAMP_FAN.inv()
        if (!telemetry.motorArmed) mask = mask or LAMP_LOCK
        if (telemetry.actuatorMode == ActuatorMode.LOAD || telemetry.actuatorMode == ActuatorMode.DUMP) {
            mask = mask or LAMP_LOAD
        }
        if (telemetry.fanPct > 0) mask = mask or LAMP_FAN
        return mask
    }

    private companion object {
        const val LAMP_LOCK = 2
        const val LAMP_LOAD = 4
        const val LAMP_FAN = 8
    }
}
