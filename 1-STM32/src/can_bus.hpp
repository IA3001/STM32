#pragma once

#include "core/can_protocol.hpp"

#include <cstdint>

namespace CanBus {

enum class Mode {
    Normal,
    Silent,
};

struct StartupResult {
    bool loopbackPassed;
    bool listening;
    Mode mode;
};

using Frame = smartmine::CanFrame;

StartupResult start(bool silent);
bool receive(Frame &frame);
uint32_t errorCount();
uint32_t lastError();
const char *modeName(Mode mode);

}  // CanBus 命名空间
