#pragma once

#include <cstdint>

// 光敏传感器（PF8 / ADC3_IN6）：非阻塞轮询，按周期采样 10 次取均值后换算 LightPct。
class LightSensor {
public:
    bool init();

    // 每轮调用：周期到后启动一次 ADC 转换，完成时读结果。
    void tick(uint32_t nowMs);

    // 新样本就绪时返回 true 并给出 0..100 的亮度；否则返回 false。
    bool consume(uint8_t &lightPct);

private:
    static constexpr uint32_t kSampleIntervalMs = 100;
    static constexpr unsigned kSamplesPerReading = 10;

    bool initialized_ = false;
    bool converting_ = false;
    uint32_t nextSampleAtMs_ = 0;
    uint32_t conversionStartedMs_ = 0;
    uint16_t samples_[kSamplesPerReading] = {};
    unsigned sampleCount_ = 0;
    bool hasReading_ = false;
    uint8_t reading_ = 100;
};
