#include "iotda_serial.hpp"

#include "stm32f1xx_hal.h"

namespace {
constexpr unsigned kRxSize = 2048;
constexpr uint32_t kRxErrors = USART_SR_ORE | USART_SR_FE | USART_SR_NE | USART_SR_PE;
UART_HandleTypeDef modem{};
volatile uint8_t rxRing[kRxSize];
volatile unsigned rxHead = 0;
volatile unsigned rxTail = 0;
volatile bool rxFault = false;
const uint8_t *txCursor = nullptr;
size_t txRemaining = 0;
}  // namespace

extern "C" void USART3_IRQHandler()
{
    const uint32_t flags = USART3->SR;
    if ((flags & (kRxErrors | USART_SR_RXNE)) != 0) {
        const auto byte = static_cast<uint8_t>(USART3->DR);
        if ((flags & kRxErrors) != 0) {
            rxFault = true;
        }
        if ((flags & USART_SR_RXNE) != 0) {
            const unsigned head = rxHead;
            const unsigned next = (head + 1) % kRxSize;
            if (next == rxTail) {
                rxFault = true;
            } else {
                rxRing[head] = byte;
                rxHead = next;
            }
        }
    }
    if ((flags & USART_SR_TXE) != 0 && (USART3->CR1 & USART_CR1_TXEIE) != 0) {
        USART3->DR = *txCursor++;
        if (--txRemaining == 0) {
            CLEAR_BIT(USART3->CR1, USART_CR1_TXEIE);
        }
    }
}

namespace IotdaSerial {

bool init()
{
    __HAL_RCC_GPIOA_CLK_ENABLE();
    __HAL_RCC_GPIOB_CLK_ENABLE();
    __HAL_RCC_USART3_CLK_ENABLE();
    setReset(true);
    GPIO_InitTypeDef pin{};
    pin.Pin = GPIO_PIN_4;
    pin.Mode = GPIO_MODE_OUTPUT_PP;
    pin.Speed = GPIO_SPEED_FREQ_LOW;
    HAL_GPIO_Init(GPIOA, &pin);
    pin.Pin = GPIO_PIN_10;
    pin.Mode = GPIO_MODE_AF_PP;
    pin.Speed = GPIO_SPEED_FREQ_HIGH;
    HAL_GPIO_Init(GPIOB, &pin);
    pin.Pin = GPIO_PIN_11;
    pin.Mode = GPIO_MODE_INPUT;
    pin.Pull = GPIO_PULLUP;
    HAL_GPIO_Init(GPIOB, &pin);

    modem.Instance = USART3;
    modem.Init = {115200, UART_WORDLENGTH_8B, UART_STOPBITS_1, UART_PARITY_NONE,
                  UART_MODE_TX_RX, UART_HWCONTROL_NONE, UART_OVERSAMPLING_16};
    if (HAL_UART_Init(&modem) != HAL_OK) {
        setReset(false);
        return false;
    }
    HAL_NVIC_SetPriority(USART3_IRQn, 1, 0);
    HAL_NVIC_EnableIRQ(USART3_IRQn);
    __HAL_UART_ENABLE_IT(&modem, UART_IT_RXNE);
    return true;
}

void setReset(bool asserted)
{
    HAL_GPIO_WritePin(GPIOA, GPIO_PIN_4, asserted ? GPIO_PIN_RESET : GPIO_PIN_SET);
}

void discardRx()
{
    const auto saved = __get_PRIMASK();
    __disable_irq();
    (void)USART3->SR;
    (void)USART3->DR;
    rxTail = rxHead;
    rxFault = false;
    __set_PRIMASK(saved);
}

bool rxFaulted() { return rxFault; }

bool readByte(uint8_t &byte)
{
    const unsigned tail = rxTail;
    if (tail == rxHead) {
        return false;
    }
    byte = rxRing[tail];
    rxTail = (tail + 1) % kRxSize;
    return true;
}

bool txComplete()
{
    return (USART3->CR1 & USART_CR1_TXEIE) == 0 && (USART3->SR & USART_SR_TC) != 0;
}

bool beginTx(const uint8_t *bytes, size_t size)
{
    if (size == 0 || !txComplete()) {
        return false;
    }
    txCursor = bytes;
    txRemaining = size;
    __DMB();  // 发布缓存及长度之后才允许 TXE 中断取字节。
    SET_BIT(USART3->CR1, USART_CR1_TXEIE);
    return true;
}

void abortTx()
{
    CLEAR_BIT(USART3->CR1, USART_CR1_TXEIE);
    // 已进入移位寄存器的字节仍可送出，链路重试会立即复位 ESP8266。
}

}  // namespace IotdaSerial
