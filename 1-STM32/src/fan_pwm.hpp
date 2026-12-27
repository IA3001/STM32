#pragma once

#include "core/hardware_port.hpp"
#include "stm32f1xx_hal.h"

// 散热风扇：PA0 接 TIM2_CH1 PWM，PA6/PA7 为第二片 TB6612 的 AIN1/AIN2 方向脚。
// PA6/PA7 的默认复用是 TIM3_CH1/CH2，本外设只把它们当普通 GPIO 使用。
class FanPwm {
public:
    bool init();
    void setOutput(const smartmine::FanOutput &fan);

private:
    bool ready_ = false;
    smartmine::Direction direction_ = smartmine::Direction::Forward;
    TIM_HandleTypeDef timer_{};
};
