#pragma once

#include "device_logic.hpp"

#include <cstdint>

// DHT11 单总线传感器（PG11）：非阻塞状态机，主循环每轮推进。
// 时序敏感的高电平宽度由 PG11 的 EXTI 边沿中断用 DWT 周期计数器捕获，
// 避免主循环里的 MQTT/串口耗时造成漏采样；校验失败或超时返回 valid=false。
class Dht11Sensor {
public:
    bool init();

    // 周期到后启动一次采样；正在采样时不会被重新触发。
    void tick(uint32_t nowMs);

    // 如果没有本轮新样本，返回 false；否则返回 true 并填充 sample。
    bool consume(device::Dht11Reading &sample);

    // EXTI15_10 中断在 PG11 边沿到来时调用。
    static void onPinEdge();

private:
    enum class Stage : uint8_t {
        Idle,
        StartLow,
        WaitResponse,
        Done,
    };

    void start(uint32_t nowMs);
    void pinOutputLow();
    void pinInputWithInterrupt();
    void pinInput();
    void finish(bool valid, const uint8_t bytes[5]);
    static void captureEdge();

    static constexpr uint32_t kSamplePeriodMs = 2000;
    static constexpr uint32_t kStartLowMs = 18;
    static constexpr uint32_t kResponseTimeoutUs = 10000;

    bool initialized_ = false;
    Stage stage_ = Stage::Idle;
    uint32_t startLowAtMs_ = 0;
    uint32_t lastStartMs_ = 0;
    uint32_t responseStartedUs_ = 0;
    uint32_t cyclesPerUs_ = 1;

    // ISR 捕获状态：
    volatile uint32_t edgeIndex_ = 0;
    volatile uint32_t highStartCycles_ = 0;
    volatile uint32_t highCycles_[40] = {};
    volatile bool complete_ = false;

    uint8_t bytes_[5] = {};
    uint16_t highPulseUs_[40] = {};
    bool hasSample_ = false;
    device::Dht11Reading sample_;

    static Dht11Sensor *active_;
};
