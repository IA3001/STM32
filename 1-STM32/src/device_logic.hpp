#pragma once

// 外设同步的纯逻辑：不包含 HAL/CMSIS 头，既被 HAL 驱动调用，也在宿主机 CTest 直接验证。
// 引脚号、定时器分频和 GPIO 电平写入留在各 HAL 驱动里，这里只定义独立可核对的数据映射。

#include "core/hardware_port.hpp"

#include <cstddef>
#include <cstdint>

namespace device {

// 一次 DHT11 采样结果。valid=false 表示校验失败，要与核心约定一致。
struct Dht11Reading {
    bool valid = false;
    int16_t tempDeciC = 0;  // 十分之一摄氏度
    uint8_t humidityPct = 0;
};

// 把 40 位高电平持续时间（微秒）装成 DHT11 的 5 个字节，最高位先到。
void dht11BitsToBytes(const uint16_t highPulseUs[40], uint8_t bytes[5]);

// DHT11 五字节解码：校验和 = 前四字节之和；校验失败时 valid=false。
Dht11Reading decodeDht11(const uint8_t bytes[5]);

// 光敏：课程 lsens 驱动 10 次采样取均值，再按 100 - min(raw, 4000) / 40 换算百分比。
uint16_t averageAdc(const uint16_t *samples, size_t count);
uint8_t lightPercent(uint16_t adcRaw);

// 功能灯统一低电平点亮：返回 true 表示该 bit 对应的灯应当拉低。
bool lampLevelForBit(unsigned bit, uint8_t lampMask);

// 一个半桥（TB6612 单通道）的方向脚电平和 PWM 占空比档位。
struct DrivePins {
    bool in1 = false;
    bool in2 = false;
    uint8_t dutyPct = 0;
};

// 把核心输出的方向与百分比映射为方向脚和 0..100 的 CCR 档位。
DrivePins drivePins(smartmine::Direction direction, uint8_t powerPct);

}  // namespace device
