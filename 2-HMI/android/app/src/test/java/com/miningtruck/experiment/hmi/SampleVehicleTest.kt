package com.miningtruck.experiment.hmi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleVehicleTest {
    private val initial = sampleTelemetry.first()

    @Test
    fun `离线样例响应氛围灯与动力解锁并更新功能灯掩码`() {
        val (lit, litReceipt) = SampleVehicle.apply(initial, VehicleCommand.AmbientStrip(true))
        assertEquals(CommandReceipt.Confirmed, litReceipt)
        assertTrue(lit.ambientOn)

        val (armed, armedReceipt) = SampleVehicle.apply(lit, VehicleCommand.CarEnable(true))
        assertEquals(CommandReceipt.Confirmed, armedReceipt)
        assertTrue(armed.motorArmed)
        assertEquals(armed.lampMask and 2, 0)

        val (still, motionReceipt) = SampleVehicle.apply(
            armed,
            VehicleCommand.VehicleMotion(throttle = 40, steer = 0, durationMs = 300),
        )
        assertEquals(CommandReceipt.Confirmed, motionReceipt)
        assertEquals(40, still.speedPct)
    }

    @Test
    fun `解锁前点动被拒绝且速度保持为 0`() {
        val (next, receipt) = SampleVehicle.apply(
            initial,
            VehicleCommand.VehicleMotion(throttle = 40, steer = 0, durationMs = 300),
        )
        assertEquals(CommandReceipt.Rejected(resultCode = 2), receipt)
        assertEquals(0, next.speedPct)
        assertFalse(next.motorArmed)
    }

    @Test
    fun `告警置位安全锁并锁死动力，退出告警后需重新解锁`() {
        val armed = sampleTelemetry.last()
        val (alarmed, alarmReceipt) = SampleVehicle.apply(
            armed,
            VehicleCommand.ActuatorAction(ActuatorMode.ALARM, alarm = true),
        )
        assertEquals(CommandReceipt.Confirmed, alarmReceipt)
        assertTrue(alarmed.safetyHold)
        assertFalse(alarmed.motorArmed)
        assertEquals(0, alarmed.speedPct)
        assertEquals(ActuatorMode.ALARM, alarmed.actuatorMode)

        val (armAgain, armReceipt) = SampleVehicle.apply(alarmed, VehicleCommand.CarEnable(true))
        assertEquals(CommandReceipt.Rejected(resultCode = 2), armReceipt)
        assertFalse(armAgain.motorArmed)

        val (released, releaseReceipt) = SampleVehicle.apply(
            alarmed,
            VehicleCommand.ActuatorAction(ActuatorMode.IDLE, alarm = false),
        )
        assertEquals(CommandReceipt.Confirmed, releaseReceipt)
        assertFalse(released.safetyHold)
        assertFalse(released.motorArmed)
    }

    @Test
    fun `装卸模式映射装卸灯位且边缘策略不改变样例读数`() {
        val (loading, _) = SampleVehicle.apply(
            initial,
            VehicleCommand.ActuatorAction(ActuatorMode.LOAD, alarm = false),
        )
        assertEquals(loading.lampMask and 4, 4)

        val (policy, receipt) = SampleVehicle.apply(
            loading,
            VehicleCommand.EdgePolicy(autoHeadlight = true, autoFan = true, speedLimitPct = 40),
        )
        assertEquals(CommandReceipt.Confirmed, receipt)
        assertEquals(loading, policy)
    }
}
