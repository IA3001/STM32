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
