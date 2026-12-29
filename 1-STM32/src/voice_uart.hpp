#pragma once

#include <cstddef>
#include <cstdint>

#include "core/voice_feedback.hpp"

// SU-03T 语音反馈串口（USART2 PA2 TX，9600 8N1）。
class VoiceUart {
public:
    bool init();

    // 每轮主循环调用，发送队列中的完整 SU-03T 反馈帧。
    void tick(uint32_t nowMs);

    // 非阻塞排队一个平台配置的 uart_in 消息。
    bool send(smartmine::VoiceFeedbackMessage message);

private:
    void pollTransmit();

    bool initialized_ = false;
    smartmine::VoiceFeedbackQueue queue_;
    uint8_t txFrame_[smartmine::kVoiceFeedbackFrameSize] = {};
    size_t txOffset_ = 0;
    bool txActive_ = false;
};
