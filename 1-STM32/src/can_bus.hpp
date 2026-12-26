#pragma once

#include <cstdint>

namespace CanBus {

struct StartupResult {
    bool loopbackPassed;
    bool listening;
};

struct Frame {
    uint32_t id;
    bool extended;
    bool remote;
    uint8_t size;
    uint8_t data[8];
};

StartupResult start(bool benchAck);
bool receive(Frame &frame);

}  // namespace CanBus
