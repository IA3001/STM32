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
constexpr uint32_t kMotorCanId = 0x1ABCDE02;

struct AmbientCan {
    bool on;
};

CanFrame encodeCan(AmbientCan command);
std::optional<AmbientCan> decodeAmbientCan(const CanFrame &frame);

struct MotorCan {
    bool armed;
    int throttle;
    int steer;
    int ttl100ms;
};

std::optional<CanFrame> encodeCan(MotorCan command);
std::optional<MotorCan> decodeMotorCan(const CanFrame &frame);

}  // namespace smartmine
