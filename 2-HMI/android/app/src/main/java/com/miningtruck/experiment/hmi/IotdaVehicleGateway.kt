package com.miningtruck.experiment.hmi

import com.huaweicloud.sdk.core.auth.AbstractCredentials
import com.huaweicloud.sdk.core.auth.BasicCredentials
import com.huaweicloud.sdk.core.exception.SdkException
import com.huaweicloud.sdk.core.exception.ServiceResponseException
import com.huaweicloud.sdk.core.http.HttpConfig
import com.huaweicloud.sdk.core.region.Region
import com.huaweicloud.sdk.iotda.v5.IoTDAClient
import com.huaweicloud.sdk.iotda.v5.model.CreateCommandRequest
import com.huaweicloud.sdk.iotda.v5.model.DeviceCommandRequest
import com.huaweicloud.sdk.iotda.v5.model.ShowDeviceShadowRequest
import java.net.URI

internal class IotdaVehicleGateway(config: VehicleConfig) : VehicleGateway {
    private val deviceId = config.deviceId
    private val instanceId = config.instanceId.trim().ifEmpty { null }
    private val client = IoTDAClient.newBuilder()
        .withRegion(Region(config.region, applicationEndpoint(config.appEndpoint)))
        .withCredential(
            BasicCredentials()
                .withProjectId(config.projectId)
                .withDerivedPredicate(AbstractCredentials.DEFAULT_DERIVED_PREDICATE)
                .withAk(config.tempAk)
                .withSk(config.tempSk)
                .withSecurityToken(config.securityToken),
        )
        .withHttpConfig(HttpConfig.getDefaultHttpConfig().withConnectionTimeout(5).withReadTimeout(25))
        .build()

    override fun readTelemetry(): GatewayResult<VehicleTelemetry?> = call {
        val request = ShowDeviceShadowRequest().withDeviceId(deviceId).withInstanceId(instanceId)
        ShadowParser.parse(client.showDeviceShadow(request), deviceId)
    }

    override fun send(command: VehicleCommand): GatewayResult<CommandReceipt> = call {
        val body = DeviceCommandRequest()
            .withServiceId(SERVICE_ID)
            .withCommandName(command.kind.name)
            .withParas(command.paras)
        val request = CreateCommandRequest().withDeviceId(deviceId).withInstanceId(instanceId).withBody(body)
        CommandReceipts.judge(command, client.createCommand(request))
    }

    private inline fun <T> call(block: () -> T): GatewayResult<T> = try {
        GatewayResult.Success(block())
    } catch (error: ServiceResponseException) {
        GatewayResult.HttpError(error.httpStatusCode)
    } catch (error: SdkException) {
        GatewayResult.TransportError(error.javaClass.simpleName)
    }

    private fun applicationEndpoint(value: String): String {
        val endpoint = URI.create(if ("://" in value) value else "https://$value")
        val host = endpoint.host?.lowercase().orEmpty()
        require(endpoint.scheme == "https" && host.endsWith(".myhuaweicloud.com"))
        require(endpoint.port in setOf(-1, 443) && endpoint.userInfo == null)
        require(endpoint.path in setOf("", "/") && endpoint.query == null && endpoint.fragment == null)
        return "https://$host"
    }

    private companion object {
        const val SERVICE_ID = "SmartCockpit"
    }
}
