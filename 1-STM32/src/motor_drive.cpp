#include "motor_drive.hpp"

#include "device_logic.hpp"

namespace {

constexpr uint32_t kPwmTargetHz = 20000;
constexpr uint32_t kPwmSteps = 100;

constexpr uint16_t kLeftDirPins = GPIO_PIN_0 | GPIO_PIN_1;
constexpr uint16_t kRightDirPins = GPIO_PIN_3 | GPIO_PIN_4;
constexpr uint16_t kAllDirPins = kLeftDirPins | kRightDirPins;
constexpr uint16_t kPwmPins = GPIO_PIN_6 | GPIO_PIN_7;

// TB6612 真值表：正转 1,0；反转 0,1；滑行 0,0。
void writeDirection(uint16_t in1Pin, uint16_t in2Pin, const device::DrivePins &pins)
{
    HAL_GPIO_WritePin(GPIOC, in1Pin, pins.in1 ? GPIO_PIN_SET : GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOC, in2Pin, pins.in2 ? GPIO_PIN_SET : GPIO_PIN_RESET);
}

}  // 匿名命名空间

void MotorDrive::safeState()
{
    __HAL_RCC_GPIOB_CLK_ENABLE();
    __HAL_RCC_GPIOC_CLK_ENABLE();

    // 先写输出锁存器，再把引脚配置成推挽输出，确保任何时刻都不会出现高电平毛刺。
    HAL_GPIO_WritePin(GPIOB, kPwmPins, GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOC, kAllDirPins, GPIO_PIN_RESET);

    GPIO_InitTypeDef pin{};
    pin.Mode = GPIO_MODE_OUTPUT_PP;
    pin.Speed = GPIO_SPEED_FREQ_HIGH;
    pin.Pin = kPwmPins;
    HAL_GPIO_Init(GPIOB, &pin);
    pin.Pin = kAllDirPins;
    HAL_GPIO_Init(GPIOC, &pin);
}

bool MotorDrive::init()
{
    // 先钉住安全电平，再配定时器，最后才切 PB6/PB7 到复用推挽。
    safeState();
    __HAL_RCC_TIM4_CLK_ENABLE();

    const device::PwmTimerParams params =
        device::pwmTimerParams(HAL_RCC_GetPCLK1Freq(), kPwmTargetHz, kPwmSteps);

    timer_.Instance = TIM4;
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
    if (HAL_TIM_PWM_ConfigChannel(&timer_, &channel, TIM_CHANNEL_1) != HAL_OK ||
        HAL_TIM_PWM_ConfigChannel(&timer_, &channel, TIM_CHANNEL_2) != HAL_OK) {
        return false;
    }

    __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_1, 0);
    __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_2, 0);
    if (HAL_TIM_PWM_Start(&timer_, TIM_CHANNEL_1) != HAL_OK ||
        HAL_TIM_PWM_Start(&timer_, TIM_CHANNEL_2) != HAL_OK) {
        return false;
    }

    // 定时器输出已经稳定为低电平，此时才把 PB6/PB7 切到 TIM4 复用功能。
    GPIO_InitTypeDef pin{};
    pin.Pin = kPwmPins;
    pin.Mode = GPIO_MODE_AF_PP;
    pin.Pull = GPIO_NOPULL;
    pin.Speed = GPIO_SPEED_FREQ_HIGH;
    HAL_GPIO_Init(GPIOB, &pin);

    setOutputs({}, {});
    ready_ = true;
    return true;
}

void MotorDrive::setOutputs(const smartmine::WheelOutput &left, const smartmine::WheelOutput &right)
{
    if (!ready_) {
        return;
    }

    const device::DrivePins leftPins = device::drivePins(left.direction, left.powerPct);
    const device::DrivePins rightPins = device::drivePins(right.direction, right.powerPct);

    // 换向时先让该路占空比归零，再改方向脚，避免桥臂瞬时同时导通。
    if (left.direction != leftDirection_) {
        __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_1, 0);
        writeDirection(GPIO_PIN_0, GPIO_PIN_1, leftPins);
        leftDirection_ = left.direction;
    } else {
        writeDirection(GPIO_PIN_0, GPIO_PIN_1, leftPins);
    }
    if (right.direction != rightDirection_) {
        __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_2, 0);
        writeDirection(GPIO_PIN_3, GPIO_PIN_4, rightPins);
        rightDirection_ = right.direction;
    } else {
        writeDirection(GPIO_PIN_3, GPIO_PIN_4, rightPins);
    }

    __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_1, leftPins.dutyPct);
    __HAL_TIM_SET_COMPARE(&timer_, TIM_CHANNEL_2, rightPins.dutyPct);
}
