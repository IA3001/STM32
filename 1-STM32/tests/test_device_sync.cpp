#include "device_logic.hpp"

#include "test_support.hpp"

using namespace device;

TEST(dht11_bytes_decode_temperature_tenths_and_humidity_with_checksum)
{
    // DHT11 数据：湿度整数 56、湿度小数 0、温度整数 23、温度小数 4，校验和 = 前四字节之和。
    const uint8_t bytes[5] = {56, 0, 23, 4, 83};
    const Dht11Reading reading = decodeDht11(bytes);
    CHECK_EQ(reading.valid, true);
    CHECK_EQ(reading.humidityPct, 56);
    CHECK_EQ(reading.tempDeciC, 234);

    const uint8_t corrupted[5] = {56, 0, 23, 4, 84};
    CHECK_EQ(decodeDht11(corrupted).valid, false);
}

TEST(dht11_high_pulse_duration_classifies_bits_and_packs_msb_first)
{
    // 0 的高电平 26..28 us，1 的高电平 70 us；按 40 us 分界，40 us 本身仍算 0（与课程驱动一致）。
    // 目标字节 0x38 0x00 0x17 0x04，校验和 0x53。
    const uint8_t expected[5] = {0x38, 0x00, 0x17, 0x04, 0x53};
    uint16_t highUs[40];
    for (unsigned byteIndex = 0; byteIndex < sizeof(expected); ++byteIndex) {
        for (unsigned bit = 0; bit < 8; ++bit) {
            const unsigned index = byteIndex * 8 + bit;
            highUs[index] = (expected[byteIndex] & (0x80u >> bit)) != 0 ? 70 : 28;
        }
    }
    uint8_t decoded[5] = {};
    dht11BitsToBytes(highUs, decoded);
    for (unsigned i = 0; i < 5; ++i) {
        CHECK_EQ(decoded[i], expected[i]);
    }

    uint16_t boundaryUs[40];
    for (unsigned i = 0; i < 40; ++i) {
        boundaryUs[i] = 40;  // 40 us 算 0
    }
    uint8_t boundary[5] = {};
    dht11BitsToBytes(boundaryUs, boundary);
    for (unsigned i = 0; i < 5; ++i) {
        CHECK_EQ(boundary[i], 0);
    }
    boundaryUs[0] = 41;  // 超过 40 us 算 1，即最高位
    dht11BitsToBytes(boundaryUs, boundary);
    CHECK_EQ(boundary[0], 0x80);
}
