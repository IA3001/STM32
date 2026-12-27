#include "test_support.hpp"
#include "light_sensor.hpp"
#include "stm32f1xx_hal.h"

namespace {
GPIO_TypeDef portF;
ADC_TypeDef converter;
unsigned runtimeWaits;

void finishSample(uint32_t value)
{
    CLEAR_BIT(converter.CR2, ADC_CR2_SWSTART);
    converter.DR = value;
    SET_BIT(converter.SR, ADC_FLAG_EOC);
}
}  // namespace

ADC_TypeDef *const ADC3 = &converter;
GPIO_TypeDef *const GPIOF = &portF;
void HAL_GPIO_Init(GPIO_TypeDef *, GPIO_InitTypeDef *) {}
HAL_StatusTypeDef HAL_ADCEx_Calibration_Start(ADC_HandleTypeDef *)
{
    SET_BIT(converter.CR2, ADC_CR2_ADON);
    return HAL_OK;
}
HAL_StatusTypeDef HAL_ADC_Start(ADC_HandleTypeDef *)
{
    ++runtimeWaits;
    SET_BIT(converter.CR2, ADC_CR2_ADON | ADC_CR2_SWSTART);
    return HAL_OK;
}
HAL_StatusTypeDef HAL_ADC_Stop(ADC_HandleTypeDef *)
{
    ++runtimeWaits;
    CLEAR_BIT(converter.CR2, ADC_CR2_ADON | ADC_CR2_SWSTART);
    return HAL_OK;
}
uint32_t HAL_ADC_GetValue(ADC_HandleTypeDef *)
{
    CLEAR_BIT(converter.SR, ADC_FLAG_EOC);
    return converter.DR;
}

TEST(samples_recover_after_a_missing_eoc_without_waiting_inside_tick)
{
    LightSensor light;
    CHECK(light.init());
    uint8_t reading = 0;
    light.tick(0);
    light.tick(5);
    CHECK(!light.consume(reading));
    light.tick(6); // Timeout, drop incomplete conversion.
    finishSample(4095); // A stale EOC must not become the next sample.
    light.tick(106); // Enable and settle without issuing a conversion yet.
    CHECK_EQ(converter.CR2 & ADC_CR2_SWSTART, 0u);
    light.tick(107);
    CHECK_EQ(converter.CR2 & ADC_CR2_SWSTART, 0u);
    for (uint32_t i = 0; i < 10; ++i) {
        const uint32_t start = 108 + i * 101;
        light.tick(start);
        CHECK((converter.CR2 & ADC_CR2_SWSTART) != 0);
        CHECK_EQ(converter.SR & ADC_FLAG_EOC, 0u);
        finishSample(0);
        light.tick(start + 1);
    }
    CHECK(light.consume(reading));
    CHECK_EQ(reading, 100);
    CHECK_EQ(runtimeWaits, 0u);
}
