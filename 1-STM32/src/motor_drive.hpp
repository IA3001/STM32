#pragma once

#include "core/hardware_port.hpp"
#include "stm32f1xx_hal.h"

// TB6612 双轮差速底盘：PB6/PB7 接 TIM4_CH1/CH2 PWM，PC0/PC1 左轮方向，
// PC3/PC4 右轮方向。PWM 占空比按 100 档映射，上电与方向切换时先保证安全电平。
class MotorDrive {
public:
    static void safeState();
    bool init();

    void setOutputs(const smartmine::WheelOutput &left, const smartmine::WheelOutput &right,
                    uint32_t deadlineMs);
    void tick();
    // 仅由最高优先级 SysTick 调用，主循环在更新动力状态时短暂屏蔽中断。
    void watchdogTick(uint32_t nowMs);

private:
    struct Wheel {
        uint16_t pwmPin;
        uint16_t in1;
        uint16_t in2;
        uint32_t channel;
        smartmine::WheelOutput target;
        smartmine::Direction direction = smartmine::Direction::Coast;
        bool blanking = false;
        uint32_t blankUntilMs = 0;
    };

    void stop(Wheel &wheel, uint32_t nowMs);
    void update(Wheel &wheel, uint32_t nowMs);

    bool ready_ = false;
    bool watchdogArmed_ = false;
    uint32_t cutoffMs_ = 0;
    Wheel left_{GPIO_PIN_6, GPIO_PIN_0, GPIO_PIN_1, TIM_CHANNEL_1, {}};
    Wheel right_{GPIO_PIN_7, GPIO_PIN_3, GPIO_PIN_4, TIM_CHANNEL_2, {}};
    TIM_HandleTypeDef timer_{};
};
