#pragma once

// 高层硬件端口：纯核心与 STM32CubeF1 HAL 之间唯一的接缝。
// 核心只通过本接口输出逻辑值；引脚极性（功能灯低电平点亮、蜂鸣器高电平响）、
// 定时器分频、串口时序等全部属于适配器（HAL 层）。本文件不得包含任何 HAL 或 CMSIS 头。

#include <cstdint>
#include <string_view>

#include "core/voice_feedback.hpp"

namespace smartmine {

// 转动方向。Coast 表示输出为 0：两路 PWM 与全部方向脚都为低。
enum class Direction : uint8_t { Coast, Forward, Reverse };

struct WheelOutput {
    Direction direction = Direction::Coast;
    uint8_t powerPct = 0;  // 0..100
};

struct FanOutput {
    Direction direction = Direction::Forward;
    uint8_t powerPct = 0;  // 0..100
};

// 氛围灯的三种逻辑状态：全灭、按流水开关播放、告警时五对常亮并暂停流水。
enum class AmbientMode : uint8_t { Off, Flow, HoldAllOn };

// LampMask 的位定义，与契约 4.3 一致。
enum class Lamp : uint8_t {
    Headlight = 1,
    Lock = 2,
    Load = 4,
    Fan = 8,
    Cloud = 16,
};

// 执行器输出的完整快照。
struct ActuatorOutputs {
    WheelOutput leftWheel;
    WheelOutput rightWheel;
    uint32_t wheelDeadlineMs = 0;  // 非零动力输出的绝对到期时间（允许时钟回绕）。
    FanOutput fan;
    uint8_t lampMask = 0;  // Lamp 按位或
    bool beeperOn = false;
    AmbientMode ambient = AmbientMode::Off;
};

constexpr bool operator==(const WheelOutput &a, const WheelOutput &b)
{
    return a.direction == b.direction && a.powerPct == b.powerPct;
}

constexpr bool operator!=(const WheelOutput &a, const WheelOutput &b)
{
    return !(a == b);
}

constexpr bool operator==(const FanOutput &a, const FanOutput &b)
{
    return a.direction == b.direction && a.powerPct == b.powerPct;
}

constexpr bool operator!=(const FanOutput &a, const FanOutput &b)
{
    return !(a == b);
}

constexpr bool operator==(const ActuatorOutputs &a, const ActuatorOutputs &b)
{
    return a.leftWheel == b.leftWheel && a.rightWheel == b.rightWheel && a.wheelDeadlineMs == b.wheelDeadlineMs &&
           a.fan == b.fan && a.lampMask == b.lampMask && a.beeperOn == b.beeperOn && a.ambient == b.ambient;
}

constexpr bool operator!=(const ActuatorOutputs &a, const ActuatorOutputs &b)
{
    return !(a == b);
}

class HardwarePort {
public:
    // 启动自检的固定结果，只有复位后才能重新初始化动力。
    virtual bool motorReady() const = 0;
    // init() 时先下发完整的上电状态，之后只在任一项变化时再次调用。
    virtual void applyOutputs(const ActuatorOutputs &outputs) = 0;
    // 命令回执，发到 $oc/devices/{id}/sys/commands/response/request_id={requestId}，QoS 0。
    virtual void publishCommandResult(std::string_view requestId, std::string_view receiptJson) = 0;
    // 属性上报，发到 $oc/devices/{id}/sys/properties/report，QoS 0。
    virtual void publishProperties(std::string_view reportJson) = 0;
    // 本地语音反馈尽力发送；适配器必须非阻塞地入队。
    virtual void publishVoiceFeedback(VoiceFeedbackMessage message) = 0;
    // USART1 诊断文本，已含换行。所有视图只在调用期间有效，适配器要保留时自己复制。
    virtual void log(std::string_view lines) = 0;

protected:
    // 核心借用端口，不经基类指针销毁它。
    ~HardwarePort() = default;
};

}  // namespace smartmine
