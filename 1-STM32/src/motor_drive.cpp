#include "motor_drive.hpp"

#include "device_logic.hpp"

namespace {

constexpr uint32_t kPwmTargetHz = 20000;
constexpr uint32_t kPwmSteps = 100;
// 两次毫秒计数至少跨过 1 ms，覆盖 20 kHz PWM 的多个更新周期。
constexpr uint32_t kBlankingTicks = 2;
// 给 SysTick 中断入口和短临界区留一个节拍的裕量。
constexpr uint32_t kWatchdogMarginMs = 1;

class IrqGuard {
public:
    IrqGuard() : mask_(__get_PRIMASK()) { __disable_irq(); }
    ~IrqGuard() { __set_PRIMASK(mask_); }

private:
    uint32_t mask_;
};

bool reached(uint32_t now, uint32_t deadline)
{
    return static_cast<int32_t>(now - deadline) >= 0;
}

void setPwmMode(uint16_t pins, uint32_t mode)
{
    GPIO_InitTypeDef pin{};
    pin.Pin = pins;
    pin.Mode = mode;
    pin.Pull = GPIO_NOPULL;
    pin.Speed = GPIO_SPEED_FREQ_HIGH;
    HAL_GPIO_Init(GPIOB, &pin);
}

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

    // 等该轮真正接到运动指令后才把 PWM 引脚交给 TIM4。
    ready_ = true;
    return true;
}

void MotorDrive::stop(Wheel &wheel, uint32_t nowMs)
{
    if (wheel.direction == smartmine::Direction::Coast) {
        return;
    }
    // GPIO 输出锁存器始终为低。先断开复用，实际关断不等 CCR 的预装载更新。
    setPwmMode(wheel.pwmPin, GPIO_MODE_OUTPUT_PP);
    __DSB();
    __HAL_TIM_SET_COMPARE(&timer_, wheel.channel, 0);
    HAL_GPIO_WritePin(GPIOC, wheel.in1 | wheel.in2, GPIO_PIN_RESET);
    wheel.direction = smartmine::Direction::Coast;
    wheel.blanking = true;
    wheel.blankUntilMs = nowMs + kBlankingTicks;
}

void MotorDrive::update(Wheel &wheel, uint32_t nowMs)
{
    const auto pins = device::drivePins(wheel.target.direction, wheel.target.powerPct);
    const auto direction = pins.dutyPct != 0 ? wheel.target.direction : smartmine::Direction::Coast;
    if (direction != wheel.direction) {
        stop(wheel, nowMs);
    }
    if (wheel.blanking) {
        if (!reached(nowMs, wheel.blankUntilMs)) {
            return;
        }
        wheel.blanking = false;
    }
    if (direction == smartmine::Direction::Coast) {
        return;
    }
    if (wheel.direction == smartmine::Direction::Coast) {
        writeDirection(wheel.in1, wheel.in2, pins);
        setPwmMode(wheel.pwmPin, GPIO_MODE_AF_PP);
        wheel.direction = direction;
    }
    __HAL_TIM_SET_COMPARE(&timer_, wheel.channel, pins.dutyPct);
}

void MotorDrive::watchdogTick(uint32_t nowMs)
{
    if (watchdogArmed_ && reached(nowMs, cutoffMs_)) {
        watchdogArmed_ = false;
        left_.target = {};
        right_.target = {};
        stop(left_, nowMs);
        stop(right_, nowMs);
    }
}

void MotorDrive::setOutputs(const smartmine::WheelOutput &left, const smartmine::WheelOutput &right,
                            uint32_t deadlineMs)
{
    if (!ready_) {
        return;
    }
    const IrqGuard guard;
    const uint32_t nowMs = HAL_GetTick();
    // deadlineMs == 0 is the latched-motion mode.  It deliberately has no
    // watchdog deadline, so subtracting the margin here would underflow and
    // immediately cut power on the first tick.
    watchdogArmed_ = deadlineMs != 0 && (left.powerPct != 0 || right.powerPct != 0);
    if (watchdogArmed_) {
        cutoffMs_ = deadlineMs - kWatchdogMarginMs;
    }
    if (watchdogArmed_ && reached(nowMs, cutoffMs_)) {
        watchdogTick(nowMs);
        return;
    }
    left_.target = left;
    right_.target = right;
    update(left_, nowMs);
    update(right_, nowMs);
}

void MotorDrive::tick()
{
    const IrqGuard guard;
    const uint32_t nowMs = HAL_GetTick();
    watchdogTick(nowMs);
    if (left_.blanking) {
        update(left_, nowMs);
    }
    if (right_.blanking) {
        update(right_, nowMs);
    }
}
