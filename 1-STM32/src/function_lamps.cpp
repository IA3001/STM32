#include "function_lamps.hpp"

#include "device_logic.hpp"
#include "stm32f1xx_hal.h"

namespace {

struct LampPin {
    GPIO_TypeDef *port;
    uint16_t pin;
};

// bit0 前照灯 PA5，bit1 锁定灯 PC5，bit2 装卸灯 PB1，bit3 风冷灯 PB2，bit4 云联动灯 PF11。
const LampPin kLampPins[5] = {
    {GPIOA, GPIO_PIN_5},
    {GPIOC, GPIO_PIN_5},
    {GPIOB, GPIO_PIN_1},
    {GPIOB, GPIO_PIN_2},
    {GPIOF, GPIO_PIN_11},
};

}  // 匿名命名空间

bool FunctionLamps::init()
{
    __HAL_RCC_GPIOA_CLK_ENABLE();
    __HAL_RCC_GPIOB_CLK_ENABLE();
    __HAL_RCC_GPIOC_CLK_ENABLE();
    __HAL_RCC_GPIOF_CLK_ENABLE();

    // 低电平点亮：先写高电平再切输出模式，五路灯上电保持熄灭。
    for (const auto &lamp : kLampPins) {
        HAL_GPIO_WritePin(lamp.port, lamp.pin, GPIO_PIN_SET);
    }

    GPIO_InitTypeDef pin{};
    pin.Mode = GPIO_MODE_OUTPUT_PP;
    pin.Speed = GPIO_SPEED_FREQ_LOW;
    pin.Pin = kLampPins[0].pin;
    HAL_GPIO_Init(kLampPins[0].port, &pin);
    pin.Pin = kLampPins[1].pin;
    HAL_GPIO_Init(kLampPins[1].port, &pin);
    pin.Pin = static_cast<uint16_t>(kLampPins[2].pin | kLampPins[3].pin);
    HAL_GPIO_Init(kLampPins[2].port, &pin);
    pin.Pin = kLampPins[4].pin;
    HAL_GPIO_Init(kLampPins[4].port, &pin);

    ready_ = true;
    setMask(0);
    return true;
}

void FunctionLamps::setMask(uint8_t lampMask)
{
    if (!ready_) {
        return;
    }
    mask_ = lampMask;
    for (unsigned bit = 0; bit < 5; ++bit) {
        const bool on = device::lampLevelForBit(bit, mask_);
        HAL_GPIO_WritePin(kLampPins[bit].port, kLampPins[bit].pin,
                          on ? GPIO_PIN_RESET : GPIO_PIN_SET);
    }
}
