#include "core/truck_core.hpp"

namespace smartmine {

TruckCore::TruckCore(HardwarePort &port)
    : port_(port)
{
}

void TruckCore::init(uint32_t nowMs)
{
    now_ = nowMs;
    refreshOutputs();
}

CommandOutcome TruckCore::onCommand(std::string_view requestId, std::string_view json, uint32_t nowMs)
{
    now_ = nowMs;
    CommandOutcome outcome;
    Command command;
    if (!parseCommand(json, command)) {
        outcome.code = ResultCode::Invalid;
    } else {
        outcome.commandName = commandName(command.kind);
        outcome.code = applyCommand(command);
        refreshOutputs();
    }
    const size_t length = formatReceipt(command, outcome.code, receipt_, sizeof(receipt_));
    if (length != 0) {
        port_.publishCommandResult(requestId, std::string_view(receipt_, length));
    }
    return outcome;
}

ResultCode TruckCore::applyCommand(const Command &command)
{
    switch (command.kind) {
    case CommandKind::CarEnable:
        motorArmed_ = command.armed;
        return ResultCode::Executed;
    default:
        return ResultCode::Invalid;
    }
}

// 由当前状态推导全部执行器输出；与上次下发的快照不同时才调用端口。
void TruckCore::refreshOutputs()
{
    ActuatorOutputs outputs;
    outputs.lampMask = motorArmed_ ? 0 : static_cast<uint8_t>(Lamp::Lock);
    outputs.ambient = ambientOn_ ? AmbientMode::Flow : AmbientMode::Off;
    if (outputs != published_) {
        published_ = outputs;
        port_.applyOutputs(outputs);
    }
}

}  // namespace smartmine
