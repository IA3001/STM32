#include "ambient_light.hpp"

#include "stm32f1xx_hal.h"

namespace {

constexpr uint32_t kStepIntervalMs = 83;
constexpr int kAllOff = -1;
constexpr int kSequence[] = {0, 1, 2, 3, 4, kAllOff, 4, 3, 2, 1, 0, kAllOff};
constexpr unsigned kStepCount = sizeof(kSequence) / sizeof(kSequence[0]);

struct LightPair {
    GPIO_TypeDef *firstPort;
    uint16_t firstPin;
    uint16_t portFPin;
};

const LightPair kPairs[] = {
    {GPIOC, GPIO_PIN_2, GPIO_PIN_0},
    {GPIOF, GPIO_PIN_12, GPIO_PIN_1},
    {GPIOF, GPIO_PIN_15, GPIO_PIN_2},
    {GPIOF, GPIO_PIN_14, GPIO_PIN_3},
    {GPIOF, GPIO_PIN_13, GPIO_PIN_4},
};

void setPair(int pairIndex, GPIO_PinState state)
{
    if (pairIndex == kAllOff) {
        return;
    }

    const auto &pair = kPairs[pairIndex];
    HAL_GPIO_WritePin(pair.firstPort, pair.firstPin, state);
    HAL_GPIO_WritePin(GPIOF, pair.portFPin, state);
}

}  // 匿名命名空间

void AmbientLight::init(uint32_t now)
{
    __HAL_RCC_GPIOC_CLK_ENABLE();
    __HAL_RCC_GPIOF_CLK_ENABLE();

    uint16_t portFPins = 0;
    for (const auto &pair : kPairs) {
        portFPins |= pair.portFPin;
        if (pair.firstPort == GPIOF) {
            portFPins |= pair.firstPin;
        }
    }

    // 低电平点亮 LED，切换引脚为输出模式前先将输出锁存器置高。
    HAL_GPIO_WritePin(GPIOC, GPIO_PIN_2, GPIO_PIN_SET);
    HAL_GPIO_WritePin(GPIOF, portFPins, GPIO_PIN_SET);

    GPIO_InitTypeDef pins{};
    pins.Mode = GPIO_MODE_OUTPUT_PP;
    pins.Speed = GPIO_SPEED_FREQ_LOW;
    pins.Pin = GPIO_PIN_2;
    HAL_GPIO_Init(GPIOC, &pins);
    pins.Pin = portFPins;
    HAL_GPIO_Init(GPIOF, &pins);

    setMode(smartmine::AmbientMode::Flow, now);
}

void AmbientLight::setMode(smartmine::AmbientMode mode, uint32_t now)
{
    using smartmine::AmbientMode;
    if (mode == mode_) {
        return;
    }
    if (mode == AmbientMode::HoldAllOn) {
        flowBeforePause_ = mode_ == AmbientMode::Flow;
        pausedAt_ = now;
        for (unsigned i = 0; i < sizeof(kPairs) / sizeof(kPairs[0]); ++i) {
            setPair(i, GPIO_PIN_RESET);
        }
    } else {
        if (mode_ == AmbientMode::HoldAllOn) {
            for (unsigned i = 0; i < sizeof(kPairs) / sizeof(kPairs[0]); ++i) {
                setPair(i, GPIO_PIN_SET);
            }
        } else if (mode_ == AmbientMode::Flow) {
            setPair(kSequence[step_], GPIO_PIN_SET);
        }
        if (mode == AmbientMode::Flow) {
            if (mode_ == AmbientMode::HoldAllOn && flowBeforePause_) {
                lastStepAt_ += now - pausedAt_;
            } else {
                lastStepAt_ = now;
                step_ = 0;
            }
            setPair(kSequence[step_], GPIO_PIN_RESET);
        }
    }
    mode_ = mode;
}

void AmbientLight::tick(uint32_t now)
{
    if (mode_ != smartmine::AmbientMode::Flow || now - lastStepAt_ < kStepIntervalMs) {
        return;
    }

    lastStepAt_ = now;
    setPair(kSequence[step_], GPIO_PIN_SET);
    step_ = (step_ + 1) % kStepCount;
    setPair(kSequence[step_], GPIO_PIN_RESET);
}
