package com.miningtruck.experiment.hmi

internal sealed interface GatewayResult<out T> {
    data class Success<T>(val value: T) : GatewayResult<T>
    data class HttpError(val httpStatus: Int) : GatewayResult<Nothing>
    data class TransportError(val cause: String) : GatewayResult<Nothing>
}

internal interface VehicleGateway {
    fun readTelemetry(): GatewayResult<VehicleTelemetry?>

    fun send(command: VehicleCommand): GatewayResult<CommandReceipt>
}
