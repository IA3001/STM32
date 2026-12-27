package com.miningtruck.experiment.hmi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleVehicleGatewayTest {
    private val gateway = SampleVehicleGateway(sampleTelemetry.first())

    private fun currentTelemetry(): VehicleTelemetry =
        (gateway.readTelemetry() as GatewayResult.Success).value!!

    private fun send(command: VehicleCommand): CommandReceipt =
        (gateway.send(command) as GatewayResult.Success).value

    @Test
    fun `离线样例响应氛围灯与动力解锁并更新功能灯掩码`() {
        assertEquals(CommandReceipt.Confirmed, send(VehicleCommand.AmbientStrip(true)))
        assertTrue(currentTelemetry().ambientOn)

        assertEquals(CommandReceipt.Confirmed, send(VehicleCommand.CarEnable(true)))
        assertTrue(currentTelemetry().motorArmed)
        assertEquals(currentTelemetry().lampMask and 2, 0)

        assertEquals(
            CommandReceipt.Confirmed,
            send(VehicleCommand.VehicleMotion(throttle = 40, steer = 0, durationMs = 300)),
        )
        assertEquals(40, currentTelemetry().speedPct)
    }

    @Test
    fun `解锁前点动被拒绝且速度保持为 0`() {
        assertEquals(
            CommandReceipt.Rejected(resultCode = 2),
            send(VehicleCommand.VehicleMotion(throttle = 40, steer = 0, durationMs = 300)),
        )
        assertEquals(0, currentTelemetry().speedPct)
        assertFalse(currentTelemetry().motorArmed)
    }

    @Test
    fun `告警置位安全锁并锁死动力，退出告警后需重新解锁`() {
        gateway.telemetry = sampleTelemetry.last()
        assertEquals(
            CommandReceipt.Confirmed,
            send(VehicleCommand.ActuatorAction(ActuatorMode.ALARM, alarm = true)),
        )
        assertTrue(currentTelemetry().safetyHold)
        assertFalse(currentTelemetry().motorArmed)
        assertEquals(0, currentTelemetry().speedPct)
        assertEquals(ActuatorMode.ALARM, currentTelemetry().actuatorMode)

        assertEquals(
            CommandReceipt.Rejected(resultCode = 2),
            send(VehicleCommand.CarEnable(true)),
        )
        assertFalse(currentTelemetry().motorArmed)

        assertEquals(
            CommandReceipt.Confirmed,
            send(VehicleCommand.ActuatorAction(ActuatorMode.IDLE, alarm = false)),
        )
        assertFalse(currentTelemetry().safetyHold)
        assertFalse(currentTelemetry().motorArmed)
    }

    @Test
    fun `装卸模式映射装卸灯位且边缘策略不改变样例读数`() {
        assertEquals(
            CommandReceipt.Confirmed,
            send(VehicleCommand.ActuatorAction(ActuatorMode.LOAD, alarm = false)),
        )
        assertEquals(currentTelemetry().lampMask and 4, 4)

        val before = currentTelemetry()
        assertEquals(
            CommandReceipt.Confirmed,
            send(VehicleCommand.EdgePolicy(autoHeadlight = true, autoFan = true, speedLimitPct = 40)),
        )
        assertEquals(before, currentTelemetry())
    }
}
