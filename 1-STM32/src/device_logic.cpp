#include "device_logic.hpp"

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
    if (checksum != bytes[4] || bytes[1] > 9 || bytes[3] > 9) {
        return reading;
    }
    // 湿度是整数部分；温度按“整数 + 小数位”合成十分之一摄氏度。
    reading.humidityPct = bytes[0];
    reading.tempDeciC = static_cast<int16_t>(bytes[2] * 10 + bytes[3]);
    reading.valid = true;
    return reading;
}

}  // namespace device
