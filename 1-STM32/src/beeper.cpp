#include "beeper.hpp"

#include "stm32f1xx_hal.h"

bool Beeper::init()
{
    __HAL_RCC_GPIOB_CLK_ENABLE();

    // 上电先输出低电平（静音）。
    HAL_GPIO_WritePin(GPIOB, GPIO_PIN_8, GPIO_PIN_RESET);
    GPIO_InitTypeDef pin{};
    pin.Pin = GPIO_PIN_8;
    pin.Mode = GPIO_MODE_OUTPUT_PP;
    pin.Speed = GPIO_SPEED_FREQ_LOW;
    HAL_GPIO_Init(GPIOB, &pin);

    ready_ = true;
    return true;
}

void Beeper::setOn(bool on)
{
    if (!ready_) {
        return;
    }
    HAL_GPIO_WritePin(GPIOB, GPIO_PIN_8, on ? GPIO_PIN_SET : GPIO_PIN_RESET);
}
