#include "dht11_sensor.hpp"
#include "stm32f1xx_hal.h"
#include "test_support.hpp"

#include <limits>

namespace {
DWT_Type clockRegisters;
CoreDebug_Type debugRegisters;
EXTI_TypeDef interruptRegisters;
GPIO_TypeDef sensorPort;

constexpr uint32_t kCyclesPerUs = 8;  // 战舰板 8 MHz 系统时钟。
constexpr uint32_t kWrap = std::numeric_limits<uint32_t>::max();
constexpr uint32_t kReleaseMs = 2018;

void startResponse(Dht11Sensor &sensor, uint32_t releaseCycles)
{
    CHECK(sensor.init());
    sensor.tick(2000);
    DWT->CYCCNT = releaseCycles;
    sensor.tick(kReleaseMs);
}

void advanceByUs(uint32_t us)
{
    DWT->CYCCNT += us * kCyclesPerUs;
}

void edgeAfter(Dht11Sensor &sensor, uint32_t us, GPIO_PinState level, uint32_t &elapsedUs)
{
    advanceByUs(us);
    elapsedUs += us;
    if ((EXTI->IMR & GPIO_PIN_11) != 0) {
        HAL_GPIO_WritePin(GPIOG, GPIO_PIN_11, level);
        Dht11Sensor::onPinEdge();
    }
    sensor.tick(kReleaseMs + elapsedUs / 1000);
}

void checkNormalFrame(uint32_t releaseCycles)
{
    Dht11Sensor sensor;
    startResponse(sensor, releaseCycles);
    uint32_t elapsedUs = 0;
    edgeAfter(sensor, 20, GPIO_PIN_RESET, elapsedUs);
    device::Dht11Reading sample;
    CHECK(!sensor.consume(sample));  // 20 µs 后只收到应答首沿，不能提前超时。
    edgeAfter(sensor, 80, GPIO_PIN_SET, elapsedUs);
    edgeAfter(sensor, 80, GPIO_PIN_RESET, elapsedUs);
    // 湿度整数/小数、温度整数/小数、校验字节；MSB 先发。
    constexpr uint8_t frame[] = {55, 0, 24, 0, 79};
    for (const auto byte : frame) {
        for (unsigned mask = 0x80; mask != 0; mask >>= 1) {
            edgeAfter(sensor, 50, GPIO_PIN_SET, elapsedUs);
            edgeAfter(sensor, (byte & mask) != 0 ? 70 : 26, GPIO_PIN_RESET, elapsedUs);
        }
    }
    CHECK(sensor.consume(sample));
    CHECK(sample.valid);
    CHECK_EQ(sample.tempDeciC, 240);
    CHECK_EQ(sample.humidityPct, 55);
    CHECK(!sensor.consume(sample));
}

void checkTimeout(uint32_t releaseCycles)
{
    Dht11Sensor sensor;
    startResponse(sensor, releaseCycles);
    device::Dht11Reading sample;
    advanceByUs(10000);
    sensor.tick(kReleaseMs + 10);
    CHECK(!sensor.consume(sample));
    advanceByUs(1);
    sensor.tick(kReleaseMs + 10);
    CHECK(sensor.consume(sample));
    CHECK(!sample.valid);
    CHECK(!sensor.consume(sample));
}
}  // namespace

DWT_Type *const DWT = &clockRegisters;
CoreDebug_Type *const CoreDebug = &debugRegisters;
EXTI_TypeDef *const EXTI = &interruptRegisters;
GPIO_TypeDef *const GPIOG = &sensorPort;
uint32_t SystemCoreClock = 8000000;

void HAL_GPIO_Init(GPIO_TypeDef *, GPIO_InitTypeDef *pin)
{
    if (pin->Mode == GPIO_MODE_IT_RISING_FALLING) {
        EXTI->IMR |= pin->Pin;
    }
}

void HAL_GPIO_WritePin(GPIO_TypeDef *port, uint16_t pin, GPIO_PinState level)
{
    port->output = level == GPIO_PIN_SET ? port->output | pin : port->output & ~pin;
}

GPIO_PinState HAL_GPIO_ReadPin(GPIO_TypeDef *port, uint16_t pin)
{
    return (port->output & pin) != 0 ? GPIO_PIN_SET : GPIO_PIN_RESET;
}

TEST(dht11_normal_frame_reports_24_degrees_and_55_percent)
{
    checkNormalFrame(100'000);
}

TEST(dht11_same_frame_survives_cycle_wrap_before_first_response_edge)
{
    checkNormalFrame(kWrap - 10 * kCyclesPerUs + 1);
}

TEST(dht11_same_frame_survives_cycle_wrap_inside_a_data_high_pulse)
{
    // 第一位的高电平在释放总线 230 µs 后开始，持续 26 µs。
    checkNormalFrame(kWrap - 240 * kCyclesPerUs + 1);
}

TEST(dht11_missing_response_times_out_only_after_10ms_without_wrap)
{
    checkTimeout(100'000);
}

TEST(dht11_missing_response_times_out_only_after_10ms_across_wrap)
{
    checkTimeout(kWrap - 10 * kCyclesPerUs + 1);
}
