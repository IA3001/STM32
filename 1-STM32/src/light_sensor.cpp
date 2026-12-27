#include "light_sensor.hpp"

#include "device_logic.hpp"
#include "stm32f1xx_hal.h"

namespace {

ADC_HandleTypeDef sensor{};
constexpr uint32_t kConversionTimeoutMs = 5;

}  // 匿名命名空间

bool LightSensor::init()
{
    __HAL_RCC_GPIOF_CLK_ENABLE();
    __HAL_RCC_ADC3_CLK_ENABLE();
    __HAL_RCC_ADC_CONFIG(RCC_ADCPCLK2_DIV2);

    GPIO_InitTypeDef pin{};
    pin.Pin = GPIO_PIN_8;
    pin.Mode = GPIO_MODE_ANALOG;
    pin.Pull = GPIO_NOPULL;
    HAL_GPIO_Init(GPIOF, &pin);

    sensor.Instance = ADC3;
    sensor.Init.DataAlign = ADC_DATAALIGN_RIGHT;
    sensor.Init.ScanConvMode = ADC_SCAN_DISABLE;
    sensor.Init.ContinuousConvMode = DISABLE;
    sensor.Init.NbrOfConversion = 1;
    sensor.Init.DiscontinuousConvMode = DISABLE;
    sensor.Init.NbrOfDiscConversion = 0;
    sensor.Init.ExternalTrigConv = ADC_SOFTWARE_START;
    if (HAL_ADC_Init(&sensor) != HAL_OK) {
        return false;
    }

    ADC_ChannelConfTypeDef channel{};
    channel.Channel = ADC_CHANNEL_6;
    channel.Rank = ADC_REGULAR_RANK_1;
    channel.SamplingTime = ADC_SAMPLETIME_239CYCLES_5;
    if (HAL_ADC_ConfigChannel(&sensor, &channel) != HAL_OK) {
        return false;
    }

    // 校准一次即可，仅初始化阶段执行；上电校准时间很短。
    if (HAL_ADCEx_Calibration_Start(&sensor) != HAL_OK) {
        return false;
    }

    initialized_ = true;
    nextSampleAtMs_ = 0;
    sampleCount_ = 0;
    return true;
}

void LightSensor::tick(uint32_t nowMs)
{
    if (!initialized_) {
        return;
    }

    if (!converting_) {
        if (static_cast<int32_t>(nowMs - nextSampleAtMs_) < 0) {
            return;
        }
        __HAL_ADC_CLEAR_FLAG(&sensor, ADC_FLAG_EOC);
        if (HAL_ADC_Start(&sensor) != HAL_OK) {
            nextSampleAtMs_ = nowMs + kSampleIntervalMs;
            return;
        }
        converting_ = true;
        conversionStartedMs_ = nowMs;
        return;
    }

    // 非阻塞读取 EOC：转换未完成时不忙等，下一轮主循环再查。
    if (__HAL_ADC_GET_FLAG(&sensor, ADC_FLAG_EOC) != RESET) {
        const uint16_t value = static_cast<uint16_t>(HAL_ADC_GetValue(&sensor));
        HAL_ADC_Stop(&sensor);
        converting_ = false;
        nextSampleAtMs_ = nowMs + kSampleIntervalMs;

        samples_[sampleCount_++] = value;
        if (sampleCount_ >= kSamplesPerReading) {
            reading_ = device::lightPercent(device::averageAdc(samples_, sampleCount_));
            sampleCount_ = 0;
            hasReading_ = true;
        }
        return;
    }

    if (static_cast<uint32_t>(nowMs - conversionStartedMs_) > kConversionTimeoutMs) {
        HAL_ADC_Stop(&sensor);
        converting_ = false;
        nextSampleAtMs_ = nowMs + kSampleIntervalMs;
    }
}

bool LightSensor::consume(uint8_t &lightPct)
{
    if (!hasReading_) {
        return false;
    }
    hasReading_ = false;
    lightPct = reading_;
    return true;
}
