#include "fan_pwm.hpp"

#include "device_logic.hpp"

namespace {

constexpr uint32_t kPwmTargetHz = 20000;
constexpr uint32_t kPwmSteps = 100;
constexpr uint16_t kFanDir1Pin = GPIO_PIN_6;
constexpr uint16_t kFanDir2Pin = GPIO_PIN_7;

}  // 匿名命名空间

bool FanPwm::init()
{
    __HAL_RCC_GPIOA_CLK_ENABLE();

    // 先拉低方向脚和 PWM 脚，再配置输出与复用，防止上电瞬间风扇转动。
    HAL_GPIO_WritePin(GPIOA, kFanDir1Pin | kFanDir2Pin, GPIO_PIN_RESET);
    GPIO_InitTypeDef pin{};
    pin.Mode = GPIO_MODE_OUTPUT_PP;
    pin.Speed = GPIO_SPEED_FREQ_HIGH;
    pin.Pin = kFanDir1Pin | kFanDir2Pin;
    HAL_GPIO_Init(GPIOA, &pin);

    HAL_GPIO_WritePin(GPIOA, GPIO_PIN_0, GPIO_PIN_RESET);

    __HAL_RCC_TIM2_CLK_ENABLE();
    const device::PwmTimerParams params =
        device::pwmTimerParams(HAL_RCC_GetPCLK1Freq(), kPwmTargetHz, kPwmSteps);

    timer_.Instance = TIM2;
    timer_.Init.Prescaler = params.prescaler;
    timer_.Init.CounterMode = TIM_COUNTERMODE_UP;
    timer_.Init.Period = params.period;
    timer_.Init.ClockDivision = TIM_CLOCKDIVISION_DIV1;
    timer_.Init.RepetitionCounter = 0;
    timer_.Init.AutoReloadPreload = TIM_AUTORELOAD_PRELOAD_ENABLE;
    if (HAL_TIM_PWM_Init(&timer_) != HAL_OK) {
        return false;
    }

    TIM_OC_InitTypeDef channel{};
    channel.OCMode = TIM_OCMODE_PWM1;
    channel.Pulse = 0;
    channel.OCPolarity = TIM_OCPOLARITY_HIGH;
    channel.OCFastMode = TIM_OCFAST_DISABLE;
    if (HAL_TIM_PWM_ConfigChannel(&timer_, &channel, TIM_CHANNEL_1) != HAL_OK) {
        return false;
    }

    __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_1, 0);
    if (HAL_TIM_PWM_Start(&timer_, TIM_CHANNEL_1) != HAL_OK) {
        return false;
    }

    // TIM2_CH1 默认引脚是 PA0，不重映射（避免与 USART2/USART3 冲突）。
    pin.Pin = GPIO_PIN_0;
    pin.Mode = GPIO_MODE_AF_PP;
    pin.Pull = GPIO_NOPULL;
    pin.Speed = GPIO_SPEED_FREQ_HIGH;
    HAL_GPIO_Init(GPIOA, &pin);

    ready_ = true;
    setOutput({});
    return true;
}

void FanPwm::setOutput(const smartmine::FanOutput &fan)
{
    if (!ready_) {
        return;
    }

    // 风扇方向脚同 TB6612：Forward = AIN1 高/AIN2 低，Reverse = 相反，0 档全部拉低。
    const device::DrivePins pins = device::drivePins(fan.direction, fan.powerPct);
    if (pins.dutyPct == 0) {
        HAL_GPIO_WritePin(GPIOA, kFanDir1Pin | kFanDir2Pin, GPIO_PIN_RESET);
        __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_1, 0);
        direction_ = smartmine::Direction::Coast;
        return;
    }
    if (fan.direction != direction_) {
        __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_1, 0);
        direction_ = fan.direction;
    }
    HAL_GPIO_WritePin(GPIOA, kFanDir1Pin, pins.in1 ? GPIO_PIN_SET : GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOA, kFanDir2Pin, pins.in2 ? GPIO_PIN_SET : GPIO_PIN_RESET);
    __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_1, pins.dutyPct);
}
