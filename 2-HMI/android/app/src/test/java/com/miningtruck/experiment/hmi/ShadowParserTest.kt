package com.miningtruck.experiment.hmi

import com.fasterxml.jackson.databind.ObjectMapper
import com.huaweicloud.sdk.iotda.v5.model.ShowDeviceShadowResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class ShadowParserTest {
    @Test
    fun `氛围灯回读必须具有晚于发送和基线的采样时间且值一致`() {
        val reading = sampleTelemetry.first().copy(ambientOn = true)
        val sent = java.time.Instant.parse("2026-12-27T10:00:00Z")
        val check = LampReadback(true, sent, "20261227T100001Z")
        assertFalse(check.matches(reading.copy(sampledAt = null)))
        assertFalse(check.matches(reading.copy(sampledAt = "20261227T100001Z")))
        assertFalse(check.matches(reading.copy(sampledAt = "20261227T100002Z", ambientOn = false)))
        assertTrue(check.matches(reading.copy(sampledAt = "20261227T100002Z")))
        assertFalse(LampReadback(true, sent, null).matches(reading.copy(sampledAt = sent.toString())))
    }

    @Test
    fun `控制页区分缺少新灯态采样与新采样不一致`() {
        val sent = java.time.Instant.parse("2026-12-27T10:00:00Z")
        val check = LampReadback(on = true, sent, previousSample = "20261227T100001Z")
        val stale = sampleTelemetry.first().copy(sampledAt = "20261227T100001Z", ambientOn = false)
        val fresh = stale.copy(sampledAt = "20261227T100002Z")

        assertEquals(R.string.command_readback_no_fresh_sample, check.status(null))
        assertEquals(R.string.command_readback_no_fresh_sample, check.status(stale))
        assertEquals(R.string.command_readback_mismatch, check.status(fresh))
        assertEquals(R.string.command_readback_confirmed, check.status(fresh.copy(ambientOn = true)))
    }

    private val mapper = ObjectMapper()

    private fun parse(json: String, deviceId: String = "1a2b3c4d5e_truck-02-board-01"): VehicleTelemetry? {
        val response = mapper.readValue(json, ShowDeviceShadowResponse::class.java)
        return ShadowParser.parse(response, deviceId)
    }

    @Test
    fun `解析 SmartCockpit 影子的基础属性和蜂鸣器状态`() {
        val telemetry = parse(
            """
            {
              "device_id": "1a2b3c4d5e_truck-02-board-01",
              "shadow": [{
                "service_id": "SmartCockpit",
                "reported": {
                  "properties": {
                    "Temp": 23.4, "Humi": 56, "LightPct": 62, "AmbientOn": true,
                    "MotorArmed": false, "SpeedPct": 0, "FanPct": 0,
                    "ActuatorMode": "IDLE", "SafetyHold": false, "LampMask": 2,
                    "DriveBootEpoch": "42",
                    "BuzzerEnabled": false, "BuzzerActive": true, "BuzzerAlarmActive": true
                  },
                  "event_time": "20261226T120000Z"
                },
                "version": 18
              }]
            }
            """.trimIndent(),
        )
        assertEquals(
            VehicleTelemetry(
                deviceId = "1a2b3c4d5e_truck-02-board-01",
                sampledAt = "20261226T120000Z",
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
                buzzerEnabled = false,
                buzzerActive = true,
                buzzerAlarmActive = true,
                managedDrive = true,
            ),
            telemetry,
        )
    }

    @Test
    fun `容忍官方样例中以字符串给出的数值属性`() {
        val telemetry = parse(
            """
            {
              "device_id": "1a2b3c4d5e_truck-02-board-01",
              "shadow": [{
                "service_id": "SmartCockpit",
                "reported": {
                  "properties": {
                    "Temp": "23.4", "Humi": "56", "LightPct": "62", "AmbientOn": true,
                    "MotorArmed": false, "SpeedPct": "0", "FanPct": "0",
                    "ActuatorMode": "IDLE", "SafetyHold": false, "LampMask": "2"
                  },
                  "event_time": "20261226T120000Z"
                }
              }]
            }
            """.trimIndent(),
        )
        assertEquals(23.4, telemetry?.tempC ?: Double.NaN, 0.0)
        assertEquals(56, telemetry?.humiPct)
        assertEquals(62, telemetry?.lightPct)
        assertEquals(2, telemetry?.lampMask)
        assertNull(telemetry?.buzzerEnabled)
        assertNull(telemetry?.buzzerActive)
        assertNull(telemetry?.buzzerAlarmActive)
    }

    @Test
    fun `首个采样前缺少温湿度时仍返回其余车况`() {
        val telemetry = parse(
            """
            {
              "device_id": "1a2b3c4d5e_truck-02-board-01",
              "shadow": [{
                "service_id": "SmartCockpit",
                "reported": {
                  "properties": {
                    "LightPct": 100, "AmbientOn": false, "MotorArmed": true,
                    "SpeedPct": 40, "FanPct": 13, "ActuatorMode": "LOAD",
                    "SafetyHold": true, "LampMask": 21
                  }
                }
              }]
            }
            """.trimIndent(),
        )
        assertEquals(null, telemetry?.tempC)
        assertEquals(null, telemetry?.humiPct)
        assertEquals(null, telemetry?.sampledAt)
        assertEquals(ActuatorMode.LOAD, telemetry?.actuatorMode)
        assertEquals(true, telemetry?.safetyHold)
    }

    @Test
    fun `缺少核心属性或属性类型非法时整条读数无效`() {
        val valid = mapOf(
            "LightPct" to 62, "AmbientOn" to true, "MotorArmed" to false, "SpeedPct" to 0,
            "FanPct" to 0, "ActuatorMode" to "IDLE", "SafetyHold" to false, "LampMask" to 2,
        )
        fun json(properties: Map<String, Any?>) = mapper.writeValueAsString(
            mapOf(
                "device_id" to "1a2b3c4d5e_truck-02-board-01",
                "shadow" to listOf(
                    mapOf(
                        "service_id" to "SmartCockpit",
                        "reported" to mapOf("properties" to properties),
                    ),
                ),
            ),
        )

        assertNull(parse(json(valid - "LightPct")))
        assertNull(parse(json(valid + ("AmbientOn" to 1))))
        assertNull(parse(json(valid + ("ActuatorMode" to "STOP"))))
        assertNull(parse(json(valid + ("SpeedPct" to 150))))
        assertNull(parse(json(valid + ("LampMask" to 32))))
        assertNull(parse(json(valid + ("FanPct" to 12.5))))
        assertEquals(parse(json(valid)), parse(json(valid + ("BuzzerEnabled" to 1) + ("BuzzerActive" to "false"))))
        assertNull(parse(json(valid), deviceId = "other-device"))
        assertNull(parse("""{"device_id":"1a2b3c4d5e_truck-02-board-01","shadow":[]}"""))
    }
}
