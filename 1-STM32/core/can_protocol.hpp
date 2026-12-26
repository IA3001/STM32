#pragma once

#include <cstdint>
#include <optional>

namespace smartmine {

struct CanFrame {
    uint32_t id = 0;
    bool extended = false;
    bool remote = false;
    uint8_t size = 0;  // DLC
    uint8_t data[8] = {};
};

constexpr uint32_t kAmbientCanId = 0x1ABCDE01;

struct AmbientCan {
    bool on;
};

CanFrame encodeCan(AmbientCan command);
std::optional<AmbientCan> decodeAmbientCan(const CanFrame &frame);

}  // namespace smartmine
