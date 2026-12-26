#pragma once

#include "core/can_protocol.hpp"

namespace CanBus {

struct StartupResult {
    bool loopbackPassed;
    bool listening;
};

using Frame = smartmine::CanFrame;

StartupResult start(bool benchAck);
bool receive(Frame &frame);

}  // CanBus 命名空间
