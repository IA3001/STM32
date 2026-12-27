#pragma once

#include "core/hardware_port.hpp"
#include "stm32f1xx_hal.h"

// TB6612 双轮差速底盘：PB6/PB7 接 TIM4_CH1/CH2 PWM，PC0/PC1 左轮方向，
// PC3/PC4 右轮方向。PWM 占空比按 100 档映射，上电与方向切换时先保证安全电平。
class MotorDrive {
public:
    // 复位后尽早调用：先拉低 PB6/PB7 与四个方向脚，避免板载上拉让电机上电抽动。
    static void safeState();

    // 配置 TIM4 与管脚复用。失败时保持安全电平并返回 false。
    bool init();

    // 按核心输出的左右轮方向和百分比更新方向脚与 PWM。输出为 0 时全部拉低。
    void setOutputs(const smartmine::WheelOutput &left, const smartmine::WheelOutput &right);

private:
    bool ready_ = false;
    smartmine::Direction leftDirection_ = smartmine::Direction::Coast;
    smartmine::Direction rightDirection_ = smartmine::Direction::Coast;
    TIM_HandleTypeDef timer_{};
};
