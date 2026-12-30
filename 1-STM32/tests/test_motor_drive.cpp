#include "fake_port.hpp"
#include "motor_drive.hpp"

using namespace smartmine;

namespace {
GPIO_TypeDef portB, portC;
TIM_TypeDef timer;
uint32_t now;
unsigned poweredDirectionChanges;
bool failRightStart;

unsigned power(unsigned wheel)
{
    const unsigned pin = GPIO_PIN_6 << wheel;
    return portB.alternate & pin ? timer.active[wheel] : (portB.output & pin ? 100 : 0);
}

void reset()
{
    portB = {};
    portC = {};
    timer = {};
    now = 0;
    poweredDirectionChanges = 0;
    failRightStart = false;
}

void pwmUpdate()
{
    for (unsigned i = 0; i < 2; ++i) {
        timer.active[i] = timer.preload[i];
    }
}
}  // namespace

GPIO_TypeDef *const GPIOB = &portB, *const GPIOC = &portC;
TIM_TypeDef *const TIM4 = &timer;
uint32_t HAL_GetTick() { return now; }

void HAL_GPIO_Init(GPIO_TypeDef *gpio, GPIO_InitTypeDef *pin)
{
    gpio->alternate &= ~pin->Pin;
    if (pin->Mode == GPIO_MODE_AF_PP) {
        gpio->alternate |= pin->Pin;
    }
}

void HAL_GPIO_WritePin(GPIO_TypeDef *gpio, uint16_t pins, GPIO_PinState state)
{
    const auto old = gpio->output;
    gpio->output = state == GPIO_PIN_SET ? old | pins : old & ~pins;
    if (gpio == GPIOC) {
        const auto changed = old ^ gpio->output;
        poweredDirectionChanges += (changed & (GPIO_PIN_0 | GPIO_PIN_1)) && power(0);
        poweredDirectionChanges += (changed & (GPIO_PIN_3 | GPIO_PIN_4)) && power(1);
    }
}

HAL_StatusTypeDef HAL_TIM_PWM_Start(TIM_HandleTypeDef *, unsigned channel)
{
    return failRightStart && channel == TIM_CHANNEL_2 ? HAL_ERROR : HAL_OK;
}

TEST(direction_does_not_change_while_the_old_pwm_compare_is_still_live)
{
    reset();
    MotorDrive motor;
    CHECK(motor.init());
    motor.setOutputs({Direction::Forward, 100}, {Direction::Forward, 50}, 500);
    pwmUpdate();
    CHECK_EQ(power(0), 100u);
    CHECK_EQ(power(1), 50u);

    motor.setOutputs({Direction::Reverse, 60}, {Direction::Forward, 50}, 500);
    CHECK_EQ(power(0), 0u);
    CHECK_EQ(power(1), 50u);
    CHECK_EQ(poweredDirectionChanges, 0u);
    CHECK_EQ(portC.output & (GPIO_PIN_0 | GPIO_PIN_1), 0u);
}

TEST(each_wheel_observes_its_own_blanking_and_only_the_latest_request_is_applied)
{
    reset();
    MotorDrive motor;
    CHECK(motor.init());
    const WheelOutput forward{Direction::Forward, 100};
    const WheelOutput reverse{Direction::Reverse, 60};
    motor.setOutputs(forward, forward, 500);
    pwmUpdate();
    motor.setOutputs(reverse, forward, 500);
    pwmUpdate();
    now = 1;
    motor.setOutputs({Direction::Reverse, 30}, reverse, 501);
    motor.tick();
    CHECK_EQ(power(0), 0u);
    CHECK_EQ(power(1), 0u);
    CHECK_EQ(portC.output, 0u);
    pwmUpdate();

    now = 2;
    motor.tick();
    pwmUpdate();
    CHECK_EQ(power(0), 30u);
    CHECK_EQ(power(1), 0u);
    CHECK_EQ(portC.output, GPIO_PIN_1);
    motor.setOutputs({Direction::Reverse, 30}, {}, 501); // Cancel the right reversal.
    now = 3;
    motor.tick();
    pwmUpdate();
    CHECK_EQ(power(1), 0u);
    CHECK_EQ(portC.output, GPIO_PIN_1);
    CHECK_EQ(poweredDirectionChanges, 0u);
}

TEST(interrupt_cuts_power_without_foreground_and_stale_outputs_cannot_restore_it)
{
    reset();
    MotorDrive motor;
    CHECK(motor.init());
    const WheelOutput forward{Direction::Forward, 100};
    motor.setOutputs(forward, forward, 500);
    pwmUpdate();
    now = 498;
    motor.watchdogTick(now);
    CHECK_EQ(power(0), 100u);
    now = 499;
    motor.watchdogTick(now);
    CHECK_EQ(power(0), 0u);
    CHECK_EQ(power(1), 0u);
    CHECK_EQ(portC.output, 0u);
    motor.setOutputs(forward, forward, 500);
    pwmUpdate();
    CHECK_EQ(power(0), 0u);
    now = 500;
    motor.tick();
    motor.setOutputs(forward, forward, 1000);
    CHECK_EQ(power(0), 0u);
    now = 501;
    motor.tick();
    pwmUpdate();
    CHECK_EQ(power(0), 100u);
    CHECK_EQ(power(1), 100u);
}

TEST(partial_timer_start_failure_keeps_both_pwm_pads_gpio_low)
{
    reset();
    failRightStart = true;
    MotorDrive motor;
    CHECK(!motor.init());
    motor.setOutputs({Direction::Forward, 100}, {Direction::Reverse, 100}, 500);
    pwmUpdate();
    CHECK_EQ(portB.alternate, 0u);
    CHECK_EQ(power(0), 0u);
    CHECK_EQ(power(1), 0u);
    CHECK_EQ(portC.output, 0u);
}

TEST(zero_deadline_latches_motor_output_without_watchdog_cutoff)
{
    reset();
    MotorDrive motor;
    CHECK(motor.init());
    const WheelOutput forward{Direction::Forward, 80};

    motor.setOutputs(forward, forward, 0);
    pwmUpdate();
    CHECK_EQ(power(0), 80u);
    CHECK_EQ(power(1), 80u);

    now = 60000;
    motor.watchdogTick(now);
    CHECK_EQ(power(0), 80u);
    CHECK_EQ(power(1), 80u);

    motor.setOutputs({}, {}, 0);
    pwmUpdate();
    CHECK_EQ(power(0), 0u);
    CHECK_EQ(power(1), 0u);
}
