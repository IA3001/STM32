#include "voice_uart.hpp"

#include "stm32f1xx_hal.h"

uint8_t voiceFrameChecksum(uint8_t type, uint8_t arg)
{
    return static_cast<uint8_t>(type ^ arg);
}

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

    // USART2 固定 8N1、115200；PA2 同时是 TIM2_CH3，这里只作串口。
    USART2->BRR = static_cast<uint16_t>(HAL_RCC_GetPCLK1Freq() / 115200u);
    USART2->CR1 = USART_CR1_UE | USART_CR1_TE | USART_CR1_RE;
    USART2->CR2 = 0;
    USART2->CR3 = 0;

    initialized_ = true;
    return true;
}

bool VoiceUart::send(FrameType type, uint8_t arg)
{
    if (!initialized_ || txCount_ + 5 > kTxCapacity) {
        return false;
    }
    const uint8_t typeByte = static_cast<uint8_t>(type);
    const uint8_t frame[5] = {kHead1, kHead2, typeByte, arg, voiceFrameChecksum(typeByte, arg)};
    for (uint8_t byte : frame) {
        txBuffer_[txHead_] = byte;
        txHead_ = (txHead_ + 1) % kTxCapacity;
        ++txCount_;
    }
    return true;
}

void VoiceUart::pollTransmit()
{
    while (txCount_ != 0 && (USART2->SR & USART_SR_TXE) != 0) {
        USART2->DR = txBuffer_[txTail_];
        txTail_ = (txTail_ + 1) % kTxCapacity;
        --txCount_;
    }
}

void VoiceUart::pollReceive()
{
    while ((USART2->SR & USART_SR_RXNE) != 0) {
        const uint8_t byte = static_cast<uint8_t>(USART2->DR);
        switch (rxState_) {
        case State::WaitHead1:
            if (byte == kHead1) {
                rxState_ = State::WaitHead2;
            }
            break;
        case State::WaitHead2:
            rxState_ = byte == kHead2 ? State::WaitType : (byte == kHead1 ? State::WaitHead2 : State::WaitHead1);
            break;
        case State::WaitType:
            rxType_ = byte;
            rxState_ = State::WaitArg;
            break;
        case State::WaitArg:
            rxArg_ = byte;
            rxState_ = State::WaitChecksum;
            break;
        case State::WaitChecksum:
            if (byte == voiceFrameChecksum(rxType_, rxArg_)) {
                if (rxCount_ < kRxQueueCapacity) {
                    rxQueue_[rxHead_] = {static_cast<FrameType>(rxType_), rxArg_};
                    rxHead_ = (rxHead_ + 1) % kRxQueueCapacity;
                    ++rxCount_;
                    ++rxFrameCount_;
                } else {
                    rxOverflow_ = true;
                }
            }
            rxState_ = State::WaitHead1;
            break;
        }
    }
}

bool VoiceUart::receive(FrameType &type, uint8_t &arg)
{
    if (rxCount_ == 0) {
        return false;
    }
    const Frame frame = rxQueue_[rxTail_];
    rxTail_ = (rxTail_ + 1) % kRxQueueCapacity;
    --rxCount_;
    type = frame.type;
    arg = frame.arg;
    return true;
}

uint32_t VoiceUart::receivedFrames() const
{
    return rxFrameCount_;
}

void VoiceUart::tick(uint32_t)
{
    if (!initialized_) {
        return;
    }
    pollTransmit();
    pollReceive();
}
