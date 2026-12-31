package com.miningtruck.experiment.hmi

import com.fasterxml.jackson.databind.ObjectMapper
import com.huaweicloud.sdk.iotda.v5.model.CreateCommandResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VehicleCommandTest {
    @Test
    fun `控制页解除时同时静音且重复操作保持关闭`() {
        val vehicle = SampleVehicleGateway(sampleTelemetry.first())
        vehicle.sendPanelCommand(VehicleCommand.BuzzerControl(true))
        vehicle.sendPanelCommand(VehicleCommand.ActuatorAction(ActuatorMode.IDLE, true))
        assertEquals(true, vehicle.telemetry.buzzerAlarmActive)
        assertEquals(true, vehicle.telemetry.buzzerEnabled)
        val clear = VehicleCommand.ActuatorAction(ActuatorMode.IDLE, false)
        repeat(2) {
            assertEquals(GatewayResult.Success(CommandReceipt.Confirmed), vehicle.sendPanelCommand(clear).receipt)
            assertEquals(R.string.command_readback_confirmed, commandReadbackForSample(clear, vehicle.telemetry))
        }
    }

    @Test
    fun `拒绝解除时停止下发且手动关闭超时单独反馈`() {
        val calls = mutableListOf<VehicleCommand>()
        var reject = true
        val gateway = object : VehicleGateway {
            override fun readTelemetry() = GatewayResult.Success(null)
            override fun send(command: VehicleCommand): GatewayResult<CommandReceipt> {
                calls.add(command)
                return when {
                    reject -> GatewayResult.Success(CommandReceipt.Rejected(2))
                    command is VehicleCommand.BuzzerControl -> GatewayResult.Success(CommandReceipt.Timeout)
                    else -> GatewayResult.Success(CommandReceipt.Confirmed)
                }
            }
        }
        val clear = VehicleCommand.ActuatorAction(ActuatorMode.IDLE, false)
        assertEquals(GatewayResult.Success(CommandReceipt.Rejected(2)), gateway.sendPanelCommand(clear).receipt)
        assertEquals(listOf(clear), calls)
        reject = false
        calls.clear()
        val partial = gateway.sendPanelCommand(clear)
        assertEquals(true, partial.manualMuteFailed)
        assertEquals(GatewayResult.Success(CommandReceipt.Confirmed), partial.receipt)
        assertEquals(listOf(clear, VehicleCommand.BuzzerControl(false)), calls)
    }

    @Test
    fun `解除告警必须核对模式联锁和两路蜂鸣请求`() {
        val clear = VehicleCommand.ActuatorAction(ActuatorMode.IDLE, false)
        val idle = sampleTelemetry.first()
        val ringing = idle.copy(buzzerAlarmActive = true, buzzerActive = true)
        val held = ringing.copy(actuatorMode = ActuatorMode.ALARM, safetyHold = true)
        val manual = idle.copy(buzzerActive = true, buzzerEnabled = true)
        assertEquals(R.string.command_readback_mismatch, commandReadbackForSample(clear, held))
        assertEquals(R.string.command_readback_mismatch, commandReadbackForSample(clear, ringing))
        assertEquals(R.string.command_readback_mismatch, commandReadbackForSample(clear, manual))
        assertEquals(R.string.command_readback_unavailable, commandReadbackForSample(clear, idle.copy(buzzerActive = null)))
        assertEquals(R.string.command_readback_confirmed, commandReadbackForSample(clear, idle))
        val test = VehicleCommand.ActuatorAction(ActuatorMode.IDLE, true)
        assertEquals(R.string.command_readback_confirmed, commandReadbackForSample(test, ringing))
        assertEquals(R.string.command_readback_mismatch, commandReadbackForSample(test, ringing.copy(motorArmed = true)))
    }

    @Test
    fun `零速采样无法判断短时前进是否发生 但可以核对停车`() {
        val stopped = sampleTelemetry.first().copy(motorArmed = true)
        val forward = VehicleCommand.VehicleMotion(40, 0, 300)

        assertEquals(R.string.command_readback_motion_not_observed, commandReadbackForSample(forward, stopped))
        assertEquals(R.string.command_readback_confirmed, commandReadbackForSample(forward, stopped.copy(speedPct = 20)))
        assertEquals(R.string.command_readback_mismatch, commandReadbackForSample(forward, stopped.copy(speedPct = -20)))
        assertEquals(
            R.string.command_readback_confirmed,
            commandReadbackForSample(VehicleCommand.VehicleMotion(0, 0, 100), stopped),
        )
        assertEquals(R.string.command_readback_mismatch, commandReadbackForSample(VehicleCommand.CarEnable(false), stopped))
        assertEquals(
            R.string.command_readback_confirmed,
            commandReadbackForSample(VehicleCommand.CarEnable(false), stopped.copy(motorArmed = false)),
        )
    }

    @Test
    fun `车辆命令序列化为契约规定的 SmartCockpit 报文`() {
        assertEquals(
            mapOf(
                "service_id" to "SmartCockpit",
                "command_name" to "AmbientStrip",
                "paras" to mapOf("on" to true),
            ),
            VehicleCommand.AmbientStrip(true).payload(),
        )
        assertEquals(
            mapOf(
                "service_id" to "SmartCockpit",
                "command_name" to "CarEnable",
                "paras" to mapOf("armed" to false),
            ),
            VehicleCommand.CarEnable(false).payload(),
        )
        assertEquals(
            mapOf(
                "service_id" to "SmartCockpit",
                "command_name" to "VehicleMotion",
                "paras" to mapOf("throttle" to 40, "steer" to -20, "duration_ms" to 300),
            ),
            VehicleCommand.VehicleMotion(40, -20, 300).payload(),
        )
        assertEquals(
            mapOf(
                "service_id" to "SmartCockpit",
                "command_name" to "VehicleMotion",
                "paras" to mapOf("throttle" to 40, "steer" to 0),
            ),
            VehicleCommand.VehicleMotion(40, 0).payload(),
        )
        assertEquals(
            mapOf(
                "service_id" to "SmartCockpit",
                "command_name" to "ActuatorAction",
                "paras" to mapOf("mode" to "LOAD", "alarm" to false),
            ),
            VehicleCommand.ActuatorAction(ActuatorMode.LOAD, false).payload(),
        )
        assertEquals(
            mapOf(
                "service_id" to "SmartCockpit",
                "command_name" to "BuzzerControl",
                "paras" to mapOf("enabled" to true),
            ),
            VehicleCommand.BuzzerControl(true).payload(),
        )
        assertEquals(
            mapOf(
                "service_id" to "SmartCockpit",
                "command_name" to "EdgePolicy",
                "paras" to mapOf(
                    "auto_headlight" to true,
                    "auto_fan" to true,
                    "speed_limit_pct" to 40,
                ),
            ),
            VehicleCommand.EdgePolicy(true, true, 40).payload(),
        )
    }

    @Test
    fun `关闭蜂鸣器在安全联锁期间必须核对告警输出已静音`() {
        val command = VehicleCommand.BuzzerControl(false)
        val mapper = ObjectMapper()
        fun receipt(enabledJson: String) = CommandReceipts.judge(
            command,
            mapper.readValue(
                """{"response":{"result_code":0,"paras":{"enabled":$enabledJson}}}""",
                CreateCommandResponse::class.java,
            ),
        )

        assertEquals(CommandReceipt.Confirmed, receipt("false"))
        assertEquals(CommandReceipt.Unconfirmed, receipt("true"))
        assertEquals(CommandReceipt.Unconfirmed, receipt("0"))
        val alarm = sampleTelemetry.first().copy(
            buzzerEnabled = false,
            buzzerActive = true,
            buzzerAlarmActive = true,
            safetyHold = true,
        )
        assertEquals(R.string.command_readback_mismatch, commandReadbackForSample(command, alarm))
        assertEquals(
            R.string.command_readback_confirmed,
            commandReadbackForSample(command, alarm.copy(buzzerActive = false)),
        )
        assertEquals(
            R.string.command_readback_mismatch,
            commandReadbackForSample(command, alarm.copy(buzzerEnabled = true)),
        )
        assertEquals(
            R.string.command_readback_unavailable,
            commandReadbackForSample(command, alarm.copy(buzzerEnabled = null)),
        )
    }

    @Test
    fun `命令参数超出契约范围时拒绝构造`() {
        assertThrows(IllegalArgumentException::class.java) { VehicleCommand.VehicleMotion(150, 0, 300) }
        assertThrows(IllegalArgumentException::class.java) { VehicleCommand.VehicleMotion(0, -101, 300) }
        assertThrows(IllegalArgumentException::class.java) { VehicleCommand.VehicleMotion(0, 0, 99) }
        assertThrows(IllegalArgumentException::class.java) { VehicleCommand.VehicleMotion(0, 0, 2001) }
        assertThrows(IllegalArgumentException::class.java) { VehicleCommand.EdgePolicy(true, true, 10) }
        assertThrows(IllegalArgumentException::class.java) { VehicleCommand.EdgePolicy(true, true, 101) }
    }

    @Test
    fun `小数结果码不能确认车辆执行`() {
        val response = ObjectMapper().readValue(
            """{"response":{"result_code":0.5,"paras":{"on":true}}}""",
            CreateCommandResponse::class.java,
        )
        assertEquals(CommandReceipt.Unconfirmed, CommandReceipts.judge(VehicleCommand.AmbientStrip(true), response))
    }

    @Test
    fun `回执 result_code 为 0 且 paras 回显入参才算车辆已确认`() {
        val mapper = ObjectMapper()
        val command = VehicleCommand.VehicleMotion(40, -20, 300)

        fun receipt(json: String) = CommandReceipts.judge(
            command,
            mapper.readValue(json, CreateCommandResponse::class.java),
        )

        assertEquals(
            CommandReceipt.Confirmed,
            receipt(
                """
                {"command_id":"b1224afb-e9f0-4916-8220-b6bab568e888",
                 "response":{"result_code":0,"paras":{"throttle":40,"steer":-20,"duration_ms":300}},
                 "error_code":null,"error_msg":null}
                """.trimIndent(),
            ),
        )
        assertEquals(
            CommandReceipt.Rejected(resultCode = 2),
            receipt("""{"command_id":"c1","response":{"result_code":2},"error_code":null,"error_msg":null}"""),
        )
        assertEquals(
            CommandReceipt.Rejected(resultCode = 1),
            receipt("""{"command_id":"c1","response":{"result_code":1},"error_code":null,"error_msg":null}"""),
        )
        assertEquals(
            CommandReceipt.Timeout,
            receipt(
                """
                {"command_id":"c1","response":null,"error_code":"IOTDA.014111",
                 "error_msg":"Command request timed out."}
                """.trimIndent(),
            ),
        )
        assertEquals(
            CommandReceipt.Offline,
            receipt("""{"command_id":"c1","response":null,"error_code":"IOTDA.014016","error_msg":"offline"}"""),
        )
        assertEquals(
            CommandReceipt.Offline,
            receipt("""{"command_id":"c1","response":null,"error_code":"IOTDA.014112","error_msg":"no sub"}"""),
        )
        assertEquals(
            CommandReceipt.Unconfirmed,
            receipt(
                """
                {"command_id":"c1","response":{"result_code":0,"paras":{"throttle":41,"steer":-20,"duration_ms":300}},
                 "error_code":null,"error_msg":null}
                """.trimIndent(),
            ),
        )
        assertEquals(
            CommandReceipt.Unconfirmed,
            receipt("""{"command_id":"c1","response":null,"error_code":"IOTDA.999999","error_msg":"x"}"""),
        )
    }
}
