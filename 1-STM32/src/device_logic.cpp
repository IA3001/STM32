#include "device_logic.hpp"

#include <cstdio>

namespace device {

void dht11BitsToBytes(const uint16_t highPulseUs[40], uint8_t bytes[5])
{
    constexpr uint16_t kBitOneThresholdUs = 40;
    for (unsigned byteIndex = 0; byteIndex < 5; ++byteIndex) {
        uint8_t value = 0;
        for (unsigned bit = 0; bit < 8; ++bit) {
            value = static_cast<uint8_t>(value << 1);
            if (highPulseUs[byteIndex * 8 + bit] > kBitOneThresholdUs) {
                value |= 1u;
            }
        }
        bytes[byteIndex] = value;
    }
}

Dht11Reading decodeDht11(const uint8_t bytes[5])
{
    Dht11Reading reading;
    const uint8_t checksum = static_cast<uint8_t>(bytes[0] + bytes[1] + bytes[2] + bytes[3]);
    if (checksum != bytes[4] || bytes[1] > 9 || bytes[3] > 9 || bytes[0] > 100) {
        return reading;
    }
    // 湿度是整数部分；温度按“整数 + 小数位”合成十分之一摄氏度。
    reading.humidityPct = bytes[0];
    reading.tempDeciC = static_cast<int16_t>(bytes[2] * 10 + bytes[3]);
    reading.valid = true;
    return reading;
}

uint16_t averageAdc(const uint16_t *samples, size_t count)
{
    if (count == 0) {
        return 0;
    }
    uint32_t sum = 0;
    for (size_t i = 0; i < count; ++i) {
        sum += samples[i];
    }
    return static_cast<uint16_t>(sum / count);
}

uint8_t lightPercent(uint16_t adcRaw)
{
    const uint16_t clamped = adcRaw > 4000 ? 4000 : adcRaw;
    return static_cast<uint8_t>(100 - clamped / 40);
}

bool lampLevelForBit(unsigned bit, uint8_t lampMask)
{
    if (bit >= 5) {
        return false;
    }
    return (lampMask & (1u << bit)) != 0;
}

DrivePins drivePins(smartmine::Direction direction, uint8_t powerPct)
{
    DrivePins pins;
    if (powerPct > 100) {
        powerPct = 100;
    }
    switch (direction) {
    case smartmine::Direction::Forward:
        pins.in1 = true;
        pins.in2 = false;
        pins.dutyPct = powerPct;
        break;
    case smartmine::Direction::Reverse:
        pins.in1 = false;
        pins.in2 = true;
        pins.dutyPct = powerPct;
        break;
    case smartmine::Direction::Coast:
        break;
    }
    if (pins.dutyPct == 0) {
        pins.in1 = false;
        pins.in2 = false;
    }
    return pins;
}

PwmTimerParams pwmTimerParams(uint32_t timerClockHz, uint32_t targetHz, uint32_t steps)
{
    PwmTimerParams params;
    if (steps < 2 || targetHz == 0 || timerClockHz == 0) {
        return params;
    }
    params.period = static_cast<uint16_t>(steps - 1);
    const uint32_t divider = timerClockHz / (targetHz * steps);
    params.prescaler = static_cast<uint16_t>(divider == 0 ? 0 : divider - 1);
    return params;
}

uint32_t pwmFrequencyHz(uint32_t timerClockHz, PwmTimerParams params)
{
    const uint32_t divider = (static_cast<uint32_t>(params.prescaler) + 1u) *
                             (static_cast<uint32_t>(params.period) + 1u);
    return divider == 0 ? 0 : timerClockHz / divider;
}

size_t formatCommandStatus(const smartmine::CommandOutcome &outcome, char *out, size_t capacity)
{
    const char *verb = outcome.code == smartmine::ResultCode::Executed ? "executed" : "rejected";
    if (outcome.commandName == "AmbientStrip" && outcome.code == smartmine::ResultCode::Executed) {
        const char *text = outcome.ambientOn ? "cloud: ambient on\r\n" : "cloud: ambient off\r\n";
        const int length = std::snprintf(out, capacity, "%s", text);
        return length > 0 && static_cast<size_t>(length) < capacity ? static_cast<size_t>(length) : 0;
    }
    if (outcome.commandName.empty()) {
        const int length = std::snprintf(out, capacity, "cloud: ambient command rejected\r\n");
        return length > 0 && static_cast<size_t>(length) < capacity ? static_cast<size_t>(length) : 0;
    }
    const int length = std::snprintf(out, capacity, "cloud: %.*s command %s\r\n",
                                     static_cast<int>(outcome.commandName.size()), outcome.commandName.data(), verb);
    return length > 0 && static_cast<size_t>(length) < capacity ? static_cast<size_t>(length) : 0;
}
}  // namespace device
