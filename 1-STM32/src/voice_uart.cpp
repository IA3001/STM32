#include "voice_uart.hpp"

#include "stm32f1xx_hal.h"

bool VoiceUart::init()
{
    __HAL_RCC_GPIOA_CLK_ENABLE();
    __HAL_RCC_USART2_CLK_ENABLE();

    // PA2 = TX 复用推挽，PA3 = RX 输入上拉（经 P7 跳线接语音模块）。
    GPIO_InitTypeDef pin{};
    pin.Pin = GPIO_PIN_2;
    pin.Mode = GPIO_MODE_AF_PP;
    pin.Pull = GPIO_NOPULL;
    pin.Speed = GPIO_SPEED_FREQ_HIGH;
    HAL_GPIO_Init(GPIOA, &pin);
    pin.Pin = GPIO_PIN_3;
    pin.Mode = GPIO_MODE_INPUT;
    pin.Pull = GPIO_PULLUP;
    HAL_GPIO_Init(GPIOA, &pin);

    // 与仓库的 SU-03T UART1 配置一致，使用 9600 8N1；PA2 同时是 TIM2_CH3。
    USART2->BRR = static_cast<uint16_t>(HAL_RCC_GetPCLK1Freq() / 9600u);
    USART2->CR1 = USART_CR1_UE | USART_CR1_TE;
    USART2->CR2 = 0;
    USART2->CR3 = 0;

    initialized_ = true;
    return true;
}

bool VoiceUart::send(smartmine::VoiceFeedbackMessage message)
{
    return initialized_ && queue_.enqueue(message);
}

void VoiceUart::pollTransmit()
{
    if (!txActive_) {
        smartmine::VoiceFeedbackMessage message;
        if (!queue_.dequeue(message) ||
            !smartmine::encodeVoiceFeedbackFrame(message, txFrame_, sizeof(txFrame_))) {
            return;
        }
        txOffset_ = 0;
        txActive_ = true;
    }

    while (txActive_ && txOffset_ < sizeof(txFrame_) && (USART2->SR & USART_SR_TXE) != 0) {
        USART2->DR = txFrame_[txOffset_++];
        if (txOffset_ == sizeof(txFrame_)) {
            txActive_ = false;
        }
    }
}

void VoiceUart::tick(uint32_t)
{
    if (!initialized_) {
        return;
    }
    pollTransmit();
}
