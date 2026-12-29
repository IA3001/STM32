#include "core/can_protocol.hpp"

namespace smartmine {
namespace {

bool matches(const CanFrame &frame, uint32_t id, uint8_t size)
{
    return frame.extended && !frame.remote && frame.id == id && frame.size == size;
}

int signedByte(uint8_t value)
{
    return value < 128 ? value : value - 256;
}

bool validMotor(MotorCan command)
{
    return command.action <= MotorCanAction::MotionOnly &&
           command.throttle >= -100 && command.throttle <= 100 &&
           command.steer >= -100 && command.steer <= 100 &&
           command.ttl100ms >= 1 && command.ttl100ms <= 20;
}

bool validActuator(ActuatorCan command)
{
    return command.mode <= ActuatorMode::Alarm &&
           command.speedLimitPct >= 20 && command.speedLimitPct <= 100;
}

}  // 匿名命名空间

CanFrame encodeCan(AmbientCan command)
{
    return {kAmbientCanId, true, false, 1, {static_cast<uint8_t>(command.on)}};
}

std::optional<AmbientCan> decodeAmbientCan(const CanFrame &frame)
{
    if (!matches(frame, kAmbientCanId, 1) || frame.data[0] > 1) {
        return std::nullopt;
    }
    return AmbientCan{frame.data[0] == 1};
}

std::optional<CanFrame> encodeCan(MotorCan command)
{
    if (!validMotor(command)) {
        return std::nullopt;
    }
    return CanFrame{kMotorCanId, true, false, 4,
                    {static_cast<uint8_t>(command.action), static_cast<uint8_t>(command.throttle),
                     static_cast<uint8_t>(command.steer), static_cast<uint8_t>(command.ttl100ms)}};
}

std::optional<MotorCan> decodeMotorCan(const CanFrame &frame)
{
    if (!matches(frame, kMotorCanId, 4)) {
        return std::nullopt;
    }
    const MotorCan command{static_cast<MotorCanAction>(frame.data[0]),
                           signedByte(frame.data[1]), signedByte(frame.data[2]), frame.data[3]};
    return validMotor(command) ? std::optional<MotorCan>{command} : std::nullopt;
}

std::optional<CanFrame> encodeCan(ActuatorCan command)
{
    if (!validActuator(command)) {
        return std::nullopt;
    }
    return CanFrame{kActuatorCanId, true, false, 3,
                    {static_cast<uint8_t>(command.mode), static_cast<uint8_t>(command.alarm),
                     static_cast<uint8_t>(command.speedLimitPct)}};
}

std::optional<ActuatorCan> decodeActuatorCan(const CanFrame &frame)
{
    if (!matches(frame, kActuatorCanId, 3) || frame.data[1] > 1) {
        return std::nullopt;
    }
    const ActuatorCan command{static_cast<ActuatorMode>(frame.data[0]), frame.data[1] == 1, frame.data[2]};
    return validActuator(command) ? std::optional<ActuatorCan>{command} : std::nullopt;
}

std::optional<BuzzerCan> decodeBuzzerCan(const CanFrame &frame)
{
    if (!matches(frame, kBuzzerCanId, 1) || frame.data[0] > 1) {
        return std::nullopt;
    }
    return BuzzerCan{frame.data[0] == 1};
}

}  // namespace smartmine
