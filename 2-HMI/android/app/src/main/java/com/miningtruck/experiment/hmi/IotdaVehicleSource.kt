package com.miningtruck.experiment.hmi

import com.huaweicloud.sdk.core.auth.AbstractCredentials
import com.huaweicloud.sdk.core.auth.BasicCredentials
import com.huaweicloud.sdk.core.http.HttpConfig
import com.huaweicloud.sdk.core.region.Region
import com.huaweicloud.sdk.iotda.v5.IoTDAClient
import com.huaweicloud.sdk.iotda.v5.model.CreateCommandRequest
import com.huaweicloud.sdk.iotda.v5.model.DeviceCommandRequest
import com.huaweicloud.sdk.iotda.v5.model.ShowDeviceShadowRequest
import java.io.Reader
import java.net.URI
import java.util.Properties
import kotlin.math.roundToInt

internal class IotdaVehicleSource private constructor(config: Properties) {
    constructor(configFile: Reader) : this(Properties().apply { load(configFile) })

    private val deviceId = config.required("IOTDA_DEVICE_ID")
    private val instanceId = config.getProperty("IOTDA_INSTANCE_ID")?.trim()?.ifEmpty { null }
    private val client = IoTDAClient.newBuilder()
        .withRegion(Region(config.required("IOTDA_REGION"), applicationEndpoint(config.required("IOTDA_APP_ENDPOINT"))))
        .withCredential(
            BasicCredentials()
                .withProjectId(config.required("IOTDA_PROJECT_ID"))
                .withDerivedPredicate(AbstractCredentials.DEFAULT_DERIVED_PREDICATE)
                .withAk(config.required("IOTDA_TEMP_AK"))
                .withSk(config.required("IOTDA_TEMP_SK"))
                .withSecurityToken(config.required("IOTDA_SECURITY_TOKEN")),
        )
        .withHttpConfig(HttpConfig.getDefaultHttpConfig().withConnectionTimeout(5).withReadTimeout(25))
        .build()

    fun read(): VehicleReading? {
        val request = ShowDeviceShadowRequest().withDeviceId(deviceId).withInstanceId(instanceId)
        val response = client.showDeviceShadow(request)
        check(response.deviceId == deviceId)
        val reported = response.shadow.orEmpty()
            .firstOrNull { it.serviceId == "SmartCockpit" }?.reported ?: return null
        val properties = reported.properties as? Map<*, *> ?: return null
        val temperature = properties["Temp"]?.toString()?.toDoubleOrNull() ?: return null
        val humidity = properties["Humi"]?.toString()?.toDoubleOrNull() ?: return null
        val sampledAt = reported.eventTime?.takeIf { it.isNotBlank() } ?: return null
        if (!temperature.isFinite() || humidity !in 0.0..100.0) return null

        return VehicleReading(deviceId, sampledAt, temperature, humidity.roundToInt())
    }

    fun setAmbientStrip(enabled: Boolean): Boolean {
        val body = DeviceCommandRequest()
            .withServiceId("SmartCockpit")
            .withCommandName("AmbientStrip")
            .withParas(mapOf("on" to enabled))
        val request = CreateCommandRequest().withDeviceId(deviceId).withInstanceId(instanceId).withBody(body)
        val result = client.createCommand(request)
        if (!result.errorCode.isNullOrBlank()) return false
        val receipt = result.response as? Map<*, *> ?: return false
        val parameters = receipt["paras"] as? Map<*, *> ?: return false
        return receipt["result_code"] == 0 && parameters["on"] == enabled
    }

    private fun Properties.required(key: String): String =
        requireNotNull(getProperty(key)?.trim()?.takeIf { it.isNotEmpty() })

    private fun applicationEndpoint(value: String): String {
        val endpoint = URI.create(if ("://" in value) value else "https://$value")
        val host = endpoint.host?.lowercase().orEmpty()
        require(endpoint.scheme == "https" && host.endsWith(".myhuaweicloud.com"))
        require(endpoint.port in setOf(-1, 443) && endpoint.userInfo == null)
        require(endpoint.path in setOf("", "/") && endpoint.query == null && endpoint.fragment == null)
        return "https://$host"
    }
}
