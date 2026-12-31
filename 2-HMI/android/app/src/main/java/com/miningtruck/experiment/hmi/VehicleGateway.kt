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

internal data class PanelCommandResult(
    val receipt: GatewayResult<CommandReceipt>,
    val manualMuteFailed: Boolean = false,
)

// 控制页的「彻底解除告警」先清除 ALARM/SafetyHold，再关闭独立的手动蜂鸣请求。
internal fun VehicleGateway.sendPanelCommand(command: VehicleCommand): PanelCommandResult {
    val result = send(command)
    if (command !is VehicleCommand.ActuatorAction || command.mode != ActuatorMode.IDLE || command.alarm ||
        result !is GatewayResult.Success || result.value != CommandReceipt.Confirmed
    ) return PanelCommandResult(result)

    val mute = send(VehicleCommand.BuzzerControl(false))
    return PanelCommandResult(
        receipt = result,
        manualMuteFailed = mute !is GatewayResult.Success || mute.value != CommandReceipt.Confirmed,
    )
}
