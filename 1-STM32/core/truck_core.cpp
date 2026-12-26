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
        outcome.code = applyCommand(command, nowMs);
        refreshOutputs();
    }
    const size_t length = formatReceipt(command, outcome.code, receipt_, sizeof(receipt_));
    if (length != 0) {
        port_.publishCommandResult(requestId, std::string_view(receipt_, length));
    }
    return outcome;
}

ResultCode TruckCore::applyCommand(const Command &command, uint32_t nowMs)
{
    switch (command.kind) {
    case CommandKind::CarEnable:
        motorArmed_ = command.armed;
        return ResultCode::Executed;
    case CommandKind::VehicleMotion: {
        if (!motorArmed_) {
            return ResultCode::Rejected;  // 锁定或 SafetyHold 时入参合法也拒绝
        }
        throttle_ = command.throttle;
        steer_ = command.steer;
        // 实际生效时长受看门狗约束：min(duration_ms, 500)。
        const uint32_t duration = static_cast<uint32_t>(command.durationMs);
        motionDeadline_ = nowMs + (duration < kMotionWatchdogMs ? duration : kMotionWatchdogMs);
        return ResultCode::Executed;
    }
    case CommandKind::AmbientStrip:
    case CommandKind::ActuatorAction:
    case CommandKind::EdgePolicy:
        return ResultCode::Invalid;
    }
    return ResultCode::Invalid;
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
