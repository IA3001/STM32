package com.miningtruck.experiment.hmi

/**
 * 离线样例模式下的本地车辆状态模拟，按契约 4.1 的车端语义响应五条命令。
 */
internal object SampleVehicle {
    private const val LAMP_LOCK = 2
    private const val LAMP_LOAD = 4
    private const val LAMP_FAN = 8

    fun apply(telemetry: VehicleTelemetry, command: VehicleCommand): Pair<VehicleTelemetry, CommandReceipt> {
        val next = when (command) {
            is VehicleCommand.AmbientStrip -> telemetry.copy(ambientOn = command.on)
            is VehicleCommand.CarEnable -> {
                if (command.armed && telemetry.safetyHold) {
                    return telemetry to CommandReceipt.Rejected(resultCode = 2)
                }
                telemetry.copy(motorArmed = command.armed)
                    .let { if (!command.armed) it.copy(speedPct = 0) else it }
            }
            is VehicleCommand.VehicleMotion -> {
                if (!telemetry.motorArmed || telemetry.safetyHold) {
                    return telemetry to CommandReceipt.Rejected(resultCode = 2)
                }
                telemetry.copy(speedPct = command.throttle.coerceIn(-100, 100))
            }
            is VehicleCommand.ActuatorAction -> {
                val alarmMode = command.mode == ActuatorMode.ALARM
                telemetry.copy(
                    actuatorMode = command.mode,
                    safetyHold = alarmMode,
                    motorArmed = if (alarmMode) false else telemetry.motorArmed,
                    speedPct = if (alarmMode) 0 else telemetry.speedPct,
                )
            }
            is VehicleCommand.EdgePolicy -> telemetry
        }
        return next.copy(lampMask = lampMaskFor(next)) to CommandReceipt.Confirmed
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
}
