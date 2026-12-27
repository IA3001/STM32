#pragma once

// 外设同步的纯逻辑：不包含 HAL/CMSIS 头，既被 HAL 驱动调用，也在宿主机 CTest 直接验证。
// 引脚号、定时器分频和 GPIO 电平写入留在各 HAL 驱动里，这里只定义独立可核对的数据映射。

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

}  // namespace device
