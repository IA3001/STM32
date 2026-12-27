package com.miningtruck.experiment.hmi

import java.io.StringReader
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VehicleConfigImportTest {
    @Test
    fun `属性文件导入 8 个 IoTDA 键与孪生服务地址和车号`() {
        val config = VehicleConfig.fromProperties(
            Properties().apply {
                load(
                    StringReader(
                        """
                        IOTDA_APP_ENDPOINT=https://example.myhuaweicloud.com
                        IOTDA_REGION=cn-north-4
                        IOTDA_PROJECT_ID=project-01
                        IOTDA_INSTANCE_ID=instance-01
                        IOTDA_DEVICE_ID=device-01
                        IOTDA_TEMP_AK=ak-01
                        IOTDA_TEMP_SK=sk-01
                        IOTDA_SECURITY_TOKEN=token-01
                        TWIN_SERVER_URL=http://192.168.1.20:8000/
                        TRUCK_ID=SIM-02
                        """.trimIndent(),
                    ),
                )
            },
        )
        assertEquals(
            VehicleConfig(
                appEndpoint = "https://example.myhuaweicloud.com",
                region = "cn-north-4",
                projectId = "project-01",
                instanceId = "instance-01",
                deviceId = "device-01",
                tempAk = "ak-01",
                tempSk = "sk-01",
                securityToken = "token-01",
                twinServerUrl = "http://192.168.1.20:8000",
                truckId = "SIM-02",
            ),
            config,
        )
    }

    @Test
    fun `缺少必填键或孪生服务地址不是根地址时拒绝导入`() {
        val base = mapOf(
            "IOTDA_APP_ENDPOINT" to "https://example.myhuaweicloud.com",
            "IOTDA_REGION" to "cn-north-4",
            "IOTDA_PROJECT_ID" to "project-01",
            "IOTDA_DEVICE_ID" to "device-01",
            "IOTDA_TEMP_AK" to "ak-01",
            "IOTDA_TEMP_SK" to "sk-01",
            "IOTDA_SECURITY_TOKEN" to "token-01",
        )
        fun props(overrides: Map<String, String>) = Properties().apply { putAll(base + overrides) }

        assertThrows(IllegalArgumentException::class.java) {
            VehicleConfig.fromProperties(props(mapOf("IOTDA_DEVICE_ID" to "")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VehicleConfig.fromProperties(props(mapOf("TWIN_SERVER_URL" to "http://192.168.1.20:8000/api/v1")))
        }
    }
}
