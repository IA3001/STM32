#include "ambient_light.hpp"
#include "beeper.hpp"
#include "can_bus.hpp"
#include "core/truck_core.hpp"
#include "dht11_sensor.hpp"
#include "fan_pwm.hpp"
#include "function_lamps.hpp"
#include "iotda_link.hpp"
#include "light_sensor.hpp"
#include "motor_drive.hpp"
#include "stm32f1xx_hal.h"
#include "voice_uart.hpp"

#include <cstdio>
#include <cstring>

namespace {

constexpr uint32_t kSerialBaud = 115200;
constexpr uint32_t kSerialTimeoutMs = 100;
constexpr uint32_t kHeartbeatIntervalMs = 1000;
constexpr unsigned kFramesPerPoll = 4;
constexpr bool kCanSilent = MINING_TRUCK_CAN_SILENT != 0;

UART_HandleTypeDef console{};
MotorDrive motor;

class BoardPort final : public smartmine::HardwarePort {
public:
    bool init(uint32_t now)
    {
        motorReady_ = motor.init();
        fanReady_ = fan_.init();
        lampsReady_ = lamps_.init();
        beeperReady_ = beeper_.init();
        dhtReady_ = dht_.init();
        lightReady_ = light_.init();
        voiceReady_ = voice_.init();
        ambient_.init(now);
        return motorReady_ && fanReady_ && lampsReady_ && beeperReady_ &&
               dhtReady_ && lightReady_ && voiceReady_;
    }

    void initStatus(char *out, size_t capacity)
    {
        std::snprintf(out, capacity, "periph: motor=%s fan=%s lamps=%s beeper=%s dht11=%s light=%s voice=%s\r\n",
                      motorReady_ ? "ok" : "fail", fanReady_ ? "ok" : "fail", lampsReady_ ? "ok" : "fail",
                      beeperReady_ ? "ok" : "fail", dhtReady_ ? "ok" : "fail",
                      lightReady_ ? "ok" : "fail", voiceReady_ ? "ok" : "fail");
    }

    void tick(uint32_t now)
    {
        motor.tick();
        ambient_.tick(now);
        dht_.tick(now);
        light_.tick(now);
        voice_.tick(now);
    }

    bool takeClimate(smartmine::ClimateSample &sample)
    {
        device::Dht11Reading reading;
        if (!dht_.consume(reading)) {
            return false;
        }
        sample.valid = reading.valid;
        sample.tempDeciC = reading.tempDeciC;
        sample.humidityPct = reading.humidityPct;
        return true;
    }

    bool takeLight(uint8_t &lightPct) { return light_.consume(lightPct); }

    bool motorReady() const override { return motorReady_; }

    void applyOutputs(const smartmine::ActuatorOutputs &outputs) override
    {
        motor.setOutputs(outputs.leftWheel, outputs.rightWheel, outputs.wheelDeadlineMs);
        ambient_.setMode(outputs.ambient, HAL_GetTick());
        fan_.setOutput(outputs.fan);
        lamps_.setMask(outputs.lampMask);
        beeper_.setOn(outputs.beeperOn);
    }

    void publishCommandResult(std::string_view requestId, std::string_view json) override
    {
        Iotda::publishCommandResult(requestId, json);
    }

    void publishProperties(std::string_view json) override { Iotda::publishProperties(json); }

    void log(std::string_view lines) override
    {
        if (lines.size() <= sizeof(consoleTx_) && HAL_UART_GetState(&console) == HAL_UART_STATE_READY) {
            std::memcpy(consoleTx_, lines.data(), lines.size());
            HAL_UART_Transmit_IT(&console, consoleTx_, lines.size());
        }
    }

private:
    AmbientLight ambient_;
    FanPwm fan_;
    FunctionLamps lamps_;
    Beeper beeper_;
    Dht11Sensor dht_;
    LightSensor light_;
    VoiceUart voice_;
    bool motorReady_ = false;
    bool fanReady_ = false;
    bool lampsReady_ = false;
    bool beeperReady_ = false;
    bool dhtReady_ = false;
    bool lightReady_ = false;
    bool voiceReady_ = false;
    uint8_t consoleTx_[320];
    static_assert(sizeof(consoleTx_) >= 300, "console TX buffer must hold full heartbeat");
};

[[noreturn]] void halt()
{
    while (true) {
        __WFI();
    }
}

bool useExternalClock()
{
    RCC_OscInitTypeDef oscillator{};
    oscillator.OscillatorType = RCC_OSCILLATORTYPE_HSE;
    oscillator.HSEState = RCC_HSE_ON;
    if (HAL_RCC_OscConfig(&oscillator) != HAL_OK) {
        return false;
    }

    RCC_ClkInitTypeDef clocks{};
    clocks.ClockType = RCC_CLOCKTYPE_SYSCLK | RCC_CLOCKTYPE_HCLK |
                       RCC_CLOCKTYPE_PCLK1 | RCC_CLOCKTYPE_PCLK2;
    clocks.SYSCLKSource = RCC_SYSCLKSOURCE_HSE;
    clocks.AHBCLKDivider = RCC_SYSCLK_DIV1;
    clocks.APB1CLKDivider = RCC_HCLK_DIV1;
    clocks.APB2CLKDivider = RCC_HCLK_DIV1;
    return HAL_RCC_ClockConfig(&clocks, FLASH_LATENCY_0) == HAL_OK;
}

void printStartupMessage(const char *message)
{
    HAL_UART_Transmit(&console, reinterpret_cast<const uint8_t *>(message),
                      std::strlen(message), kSerialTimeoutMs);
}

}  // 匿名命名空间

extern "C" void SysTick_Handler()
{
    HAL_IncTick();
    motor.watchdogTick(HAL_GetTick());
}

extern "C" void USART1_IRQHandler()
{
    HAL_UART_IRQHandler(&console);
}

extern "C" void EXTI15_10_IRQHandler()
{
    if (__HAL_GPIO_EXTI_GET_IT(GPIO_PIN_11) != RESET) {
        __HAL_GPIO_EXTI_CLEAR_IT(GPIO_PIN_11);
        Dht11Sensor::onPinEdge();
    }
}

extern "C" void HAL_UART_MspInit(UART_HandleTypeDef *uart)
{
    if (uart->Instance != USART1) {
        return;
    }

    __HAL_RCC_GPIOA_CLK_ENABLE();
    __HAL_RCC_USART1_CLK_ENABLE();

    GPIO_InitTypeDef txPin{};
    txPin.Pin = GPIO_PIN_9;
    txPin.Mode = GPIO_MODE_AF_PP;
    txPin.Speed = GPIO_SPEED_FREQ_HIGH;
    HAL_GPIO_Init(GPIOA, &txPin);

    HAL_NVIC_SetPriority(USART1_IRQn, 2, 0);
    HAL_NVIC_EnableIRQ(USART1_IRQn);
}

int main()
{
    // 上电最先钉住车轮方向与 PWM 脚为低电平（PB6/PB7 挂 24C02 上拉，防止空转）。
    MotorDrive::safeState();

    if (HAL_Init() != HAL_OK) {
        halt();
    }

    const bool externalClockReady = useExternalClock();
    console.Instance = USART1;
    console.Init.BaudRate = kSerialBaud;
    console.Init.WordLength = UART_WORDLENGTH_8B;
    console.Init.StopBits = UART_STOPBITS_1;
    console.Init.Parity = UART_PARITY_NONE;
    console.Init.Mode = UART_MODE_TX;
    console.Init.HwFlowCtl = UART_HWCONTROL_NONE;
    console.Init.OverSampling = UART_OVERSAMPLING_16;
    if (HAL_UART_Init(&console) != HAL_OK) {
        halt();
    }

    printStartupMessage("STM32F103ZET6 boot\r\n");

    bool canListening = false;
    const char *canMode = "unavailable";
    if (externalClockReady) {
        const auto can = CanBus::start(kCanSilent);
        canMode = can.listening ? CanBus::modeName(can.mode) : "unavailable";
        printStartupMessage(can.loopbackPassed ? "can loopback: ok\r\n" : "can loopback: failed\r\n");
        if (!can.listening) {
            printStartupMessage("can listen: failed\r\n");
        } else {
            char canStatus[96];
            std::snprintf(canStatus, sizeof(canStatus), "can listen: 500 kbit/s %s\r\n",
                          CanBus::modeName(can.mode));
            printStartupMessage(canStatus);
        }
        canListening = can.listening;
    } else {
        printStartupMessage("can disabled: HSE clock unavailable\r\n");
    }

    BoardPort port;
    smartmine::TruckCore core(port);
    uint32_t lastHeartbeatAt = HAL_GetTick();
    port.init(lastHeartbeatAt);
    char periphStatus[128];
    port.initStatus(periphStatus, sizeof(periphStatus));
    printStartupMessage(periphStatus);
    core.init(lastHeartbeatAt);
    Iotda::start(HAL_GetTick());
    const char *printedCloudStatus = nullptr;

    while (true) {
        if (canListening) {
            CanBus::Frame frame;
            for (unsigned i = 0; i < kFramesPerPoll && CanBus::receive(frame); ++i) {
                core.onCanFrame(frame, HAL_GetTick());
            }
        }

        uint32_t now = HAL_GetTick();
        core.tick(now);
        port.tick(now);

        smartmine::ClimateSample climate;
        if (port.takeClimate(climate)) {
            core.onClimateSample(climate, now);
        }
        uint8_t lightPct = 0;
        if (port.takeLight(lightPct)) {
            core.onLightSample(lightPct, now);
        }

        Iotda::poll(core, HAL_GetTick());
        now = HAL_GetTick();
        core.tick(now);
        if (Iotda::status() != printedCloudStatus && HAL_UART_GetState(&console) == HAL_UART_STATE_READY) {
            printedCloudStatus = Iotda::status();
            port.log(printedCloudStatus);
        }
        if (now - lastHeartbeatAt >= kHeartbeatIntervalMs && HAL_UART_GetState(&console) == HAL_UART_STATE_READY) {
            lastHeartbeatAt = now;
            core.reportCanHeartbeat(canMode, CanBus::errorCount(), CanBus::lastError());
        }
    }
}
