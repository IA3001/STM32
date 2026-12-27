#pragma once

#include <cstddef>
#include <cstdint>

// 语音模块串口骨架（USART2：PA2 TX / PA3 RX，115200 8N1）。
// 只提供非阻塞收发与帧缓冲，ASR02 的具体词条表和播报协议不在 v0.2 范围。
class VoiceUart {
public:
    enum class FrameType : uint8_t {
        CommandAck = 0x01,  // 预留：向模组下发指令确认
        Speak = 0x02,       // 预留：向模组播报固定提示
        AsrEvent = 0x10,    // 预留：模组上报识别结果
    };

    bool init();

    // 每轮主循环调用：把发送队列逐字节送出，并收集收到的完整帧。
    void tick(uint32_t nowMs);

    // 非阻塞排队一帧到发送队列；队列满时返回 false。
    bool send(FrameType type, uint8_t arg);

    // 取出一帧收到的完整消息；没有时返回 false。
    bool receive(FrameType &type, uint8_t &arg);

    // 模块最近是否收到过数据，仅用于诊断打印。
    uint32_t receivedFrames() const;

private:
    enum class State : uint8_t { WaitHead1, WaitHead2, WaitType, WaitArg, WaitChecksum };

    void pollTransmit();
    void pollReceive();

    static constexpr uint8_t kHead1 = 0xAA;
    static constexpr uint8_t kHead2 = 0x55;
    static constexpr size_t kTxCapacity = 64;
    static constexpr size_t kRxQueueCapacity = 16;

    struct Frame {
        FrameType type = FrameType::CommandAck;
        uint8_t arg = 0;
    };

    bool initialized_ = false;
    uint8_t txBuffer_[kTxCapacity] = {};
    size_t txHead_ = 0;
    size_t txTail_ = 0;
    size_t txCount_ = 0;
    State rxState_ = State::WaitHead1;
    uint8_t rxType_ = 0;
    uint8_t rxArg_ = 0;
    Frame rxQueue_[kRxQueueCapacity] = {};
    size_t rxHead_ = 0;
    size_t rxTail_ = 0;
    size_t rxCount_ = 0;
    uint32_t rxFrameCount_ = 0;
    bool rxOverflow_ = false;
};

// 帧格式：0xAA 0x55 type arg checksum（校验 = type ^ arg）。纯粹用于骨架收发，
// 与 ASR02 出厂协议不一定相同；接入具体协议时替换此文件内部即可。
uint8_t voiceFrameChecksum(uint8_t type, uint8_t arg);
