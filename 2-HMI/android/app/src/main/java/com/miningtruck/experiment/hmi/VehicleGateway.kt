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

// 只有控制页的「解除告警」需要同时撤销手动蜂鸣，单条车端指令仍各自独立。
internal fun VehicleGateway.sendPanelCommand(command: VehicleCommand): PanelCommandResult {
    val result = send(command)
    if (command !is VehicleCommand.ActuatorAction || command.mode != ActuatorMode.IDLE || command.alarm ||
        result !is GatewayResult.Success || result.value != CommandReceipt.Confirmed
    ) return PanelCommandResult(result)

    val mute = send(VehicleCommand.BuzzerControl(false))
    return PanelCommandResult(mute, mute !is GatewayResult.Success || mute.value != CommandReceipt.Confirmed)
}
