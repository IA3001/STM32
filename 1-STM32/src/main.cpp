#include "ambient_light.hpp"
#include "can_bus.hpp"
#include "iotda_link.hpp"
#include "stm32f1xx_hal.h"

#include <cstdio>
#include <cstring>

namespace {

constexpr uint32_t kSerialBaud = 115200;
constexpr uint32_t kSerialTimeoutMs = 100;
constexpr uint32_t kHeartbeatIntervalMs = 1000;
constexpr unsigned kFramesPerPoll = 4;
constexpr uint32_t kAmbientTestId = 0x1ABCDE01;
constexpr bool kBenchCanAck = MINING_TRUCK_BENCH_CAN_ACK != 0;

UART_HandleTypeDef console{};
char heartbeat[96];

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
}

extern "C" void USART1_IRQHandler()
{
    HAL_UART_IRQHandler(&console);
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
    if (externalClockReady) {
        const auto can = CanBus::start(kBenchCanAck);
        printStartupMessage(can.loopbackPassed ? "can loopback: ok\r\n" : "can loopback: failed\r\n");
        if (!can.listening) {
            printStartupMessage("can listen: failed\r\n");
        } else {
            printStartupMessage(kBenchCanAck ? "can listen: 500 kbit/s bench ACK\r\n" : "can listen: 500 kbit/s silent\r\n");
        }
        canListening = can.listening;
    } else {
        printStartupMessage("can disabled: HSE clock unavailable\r\n");
    }

    AmbientLight ambientLight;
    uint32_t lastHeartbeatAt = HAL_GetTick();
    uint32_t receivedFrames = 0;
    uint32_t ambientCommands = 0;
    int lastAmbientPayload = -1;
    ambientLight.init(lastHeartbeatAt);
    Iotda::start();
    const char *printedCloudStatus = nullptr;

    while (true) {
        if (canListening) {
            CanBus::Frame frame;
            for (unsigned i = 0; i < kFramesPerPoll && CanBus::receive(frame); ++i) {
                ++receivedFrames;
                if (frame.extended && !frame.remote && frame.id == kAmbientTestId &&
                    frame.size == 1 && frame.data[0] <= 1) {
                    ambientLight.setEnabled(frame.data[0] == 1, HAL_GetTick());
                    ++ambientCommands;
                    lastAmbientPayload = frame.data[0];
                }
            }
        }

        const uint32_t now = HAL_GetTick();
        ambientLight.tick(now);
        Iotda::poll(ambientLight);
        if (Iotda::status() != printedCloudStatus && HAL_UART_GetState(&console) == HAL_UART_STATE_READY) {
            printedCloudStatus = Iotda::status();
            printStartupMessage(printedCloudStatus);
        }
        if (now - lastHeartbeatAt >= kHeartbeatIntervalMs && HAL_UART_GetState(&console) == HAL_UART_STATE_READY) {
            lastHeartbeatAt = now;
            char lastAmbientFrame[12] = "none";
            if (lastAmbientPayload >= 0) {
                std::snprintf(lastAmbientFrame, sizeof(lastAmbientFrame), "%08lX#%02X",
                              static_cast<unsigned long>(kAmbientTestId), static_cast<unsigned>(lastAmbientPayload));
            }
            const int length = std::snprintf(heartbeat, sizeof(heartbeat),
                                             "heartbeat can_rx=%lu ambient_cmds=%lu last_ambient=%s\r\n",
                                             static_cast<unsigned long>(receivedFrames),
                                             static_cast<unsigned long>(ambientCommands), lastAmbientFrame);
            if (length > 0 && length < static_cast<int>(sizeof(heartbeat))) {
                HAL_UART_Transmit_IT(&console, reinterpret_cast<const uint8_t *>(heartbeat), length);
            }
        }
    }
}
