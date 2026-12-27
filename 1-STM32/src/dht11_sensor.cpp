#include "dht11_sensor.hpp"

#include "stm32f1xx_hal.h"

namespace {

constexpr uint16_t kDhtPin = GPIO_PIN_11;
constexpr uint32_t kMicrosPerSecond = 1000000u;

bool elapsedMs(uint32_t now, uint32_t since, uint32_t period)
{
    return static_cast<uint32_t>(now - since) >= period;
}

}  // 匿名命名空间

Dht11Sensor *Dht11Sensor::active_ = nullptr;

bool Dht11Sensor::init()
{
    __HAL_RCC_GPIOG_CLK_ENABLE();
    __HAL_RCC_AFIO_CLK_ENABLE();

    pinInput();

    // 使能 DWT 周期计数器（Cortex-M3 支持），用于非阻塞 us 计时。
    CoreDebug->DEMCR |= CoreDebug_DEMCR_TRCENA_Msk;
    DWT->CYCCNT = 0;
    DWT->CTRL |= DWT_CTRL_CYCCNTENA_Msk;
    cyclesPerUs_ = SystemCoreClock / kMicrosPerSecond;
    if (cyclesPerUs_ == 0) {
        cyclesPerUs_ = 1;
    }

    initialized_ = true;
    lastStartMs_ = 0;
    stage_ = Stage::Idle;
    active_ = this;
    return true;
}

void Dht11Sensor::pinOutputLow()
{
    HAL_GPIO_WritePin(GPIOG, kDhtPin, GPIO_PIN_RESET);
    GPIO_InitTypeDef pin{};
    pin.Pin = kDhtPin;
    pin.Mode = GPIO_MODE_OUTPUT_PP;
    pin.Pull = GPIO_NOPULL;
    pin.Speed = GPIO_SPEED_FREQ_HIGH;
    HAL_GPIO_Init(GPIOG, &pin);
}

void Dht11Sensor::pinInputWithInterrupt()
{
    GPIO_InitTypeDef pin{};
    pin.Pin = kDhtPin;
    pin.Mode = GPIO_MODE_IT_RISING_FALLING;
    pin.Pull = GPIO_PULLUP;
    HAL_GPIO_Init(GPIOG, &pin);
    __HAL_GPIO_EXTI_CLEAR_IT(kDhtPin);
    HAL_NVIC_SetPriority(EXTI15_10_IRQn, 3, 0);
    HAL_NVIC_EnableIRQ(EXTI15_10_IRQn);
}

void Dht11Sensor::pinInput()
{
    GPIO_InitTypeDef pin{};
    pin.Pin = kDhtPin;
    pin.Mode = GPIO_MODE_INPUT;
    pin.Pull = GPIO_PULLUP;
    HAL_GPIO_Init(GPIOG, &pin);
}

void Dht11Sensor::start(uint32_t nowMs)
{
    lastStartMs_ = nowMs;
    startLowAtMs_ = nowMs;
    edgeIndex_ = 0;
    complete_ = false;
    for (unsigned i = 0; i < 40; ++i) {
        highCycles_[i] = 0;
    }
    stage_ = Stage::StartLow;
    pinOutputLow();
}

void Dht11Sensor::finish(bool valid, const uint8_t bytes[5])
{
    // 关闭 EXTI 并释放总线为空闲输入上拉。
    EXTI->IMR &= ~kDhtPin;
    EXTI->FTSR &= ~kDhtPin;
    EXTI->RTSR &= ~kDhtPin;
    __HAL_GPIO_EXTI_CLEAR_IT(kDhtPin);
    pinInput();
    for (unsigned i = 0; i < 5; ++i) {
        bytes_[i] = bytes[i];
    }
    if (valid) {
        sample_ = device::decodeDht11(bytes_);
    } else {
        sample_ = device::Dht11Reading{};
    }
    hasSample_ = true;
    stage_ = Stage::Idle;
}

void Dht11Sensor::tick(uint32_t nowMs)
{
    if (!initialized_) {
        return;
    }

    if (stage_ == Stage::Idle) {
        if (elapsedMs(nowMs, lastStartMs_, kSamplePeriodMs)) {
            start(nowMs);
        }
        return;
    }

    if (stage_ == Stage::StartLow) {
        if (elapsedMs(nowMs, startLowAtMs_, kStartLowMs)) {
            // 释放总线，等待传感器应答的 80 us 低电平与 80 us 高电平。
            edgeIndex_ = 0;
            highStartCycles_ = 0;
            responseStartedCycles_ = DWT->CYCCNT;
            stage_ = Stage::WaitResponse;
            pinInputWithInterrupt();
        }
        return;
    }

    if (stage_ == Stage::WaitResponse) {
        if (complete_) {
            // 83 个边沿后完成：第 0/1 次是应答，从第 4 个边沿开始每 2 个边沿为一个数据位。
            for (unsigned i = 0; i < 40; ++i) {
                const uint32_t us = highCycles_[i] / cyclesPerUs_;
                highPulseUs_[i] = static_cast<uint16_t>(us > 0xFFFFu ? 0xFFFFu : us);
            }
            device::dht11BitsToBytes(highPulseUs_, bytes_);
            finish(true, bytes_);
        } else {
            // 先取 32 位周期数的模差，不能对已经换算成微秒的计数值做减法。
            const uint32_t elapsedCycles = DWT->CYCCNT - responseStartedCycles_;
            if (elapsedCycles / cyclesPerUs_ > kResponseTimeoutUs) {
                finish(false, bytes_);
            }
        }
    }
}

void Dht11Sensor::captureEdge()
{
    Dht11Sensor *self = active_;
    if (self == nullptr || self->stage_ != Stage::WaitResponse) {
        return;
    }
    const uint32_t now = DWT->CYCCNT;
    const bool high = HAL_GPIO_ReadPin(GPIOG, kDhtPin) == GPIO_PIN_SET;
    const uint32_t edge = self->edgeIndex_ + 1;
    self->edgeIndex_ = edge;

    // 边沿 1：传感器拉低应答低电平；边沿 2：应答高电平开始；
    // 边沿 3：应答高电平结束并开始第一位低电平；之后交替捕获 40 位高电平。
    if (edge < 4) {
        return;
    }
    if ((edge & 1u) == 0u && high) {
        self->highStartCycles_ = now;
    } else if ((edge & 1u) == 1u && !high) {
        const uint32_t width = now - self->highStartCycles_;
        const uint32_t bit = (edge - 4) / 2;
        if (bit < 40) {
            self->highCycles_[bit] = width;
        }
        if (bit + 1 >= 40) {
            self->complete_ = true;
        }
    }
}

void Dht11Sensor::onPinEdge()
{
    captureEdge();
}

bool Dht11Sensor::consume(device::Dht11Reading &sample)
{
    if (!hasSample_) {
        return false;
    }
    hasSample_ = false;
    sample = sample_;
    return true;
}
