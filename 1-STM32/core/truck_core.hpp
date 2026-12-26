#pragma once

// 矿卡车端核心：安全锁、运动看门狗、SafetyHold、边缘自治策略，以及 MQTT 命令和 CAN 帧
// 的编解码。只依赖 C++ 标准库的 <cstdint>/<string_view>/<cstdio>，不包含 HAL 或 CMSIS 头，
// 因此同一份源码既交叉编译进固件，也在宿主机上被 CTest 直接运行。

#include "core/hardware_port.hpp"

#include <cstdint>
#include <string_view>

namespace smartmine {

// CAN 数据帧，字段与 HAL 的 CanBus::Frame 一一对应。
struct CanFrame {
    uint32_t id = 0;
    bool extended = false;
    bool remote = false;
    uint8_t size = 0;  // DLC
    uint8_t data[8] = {};
};

// 装卸动作模式，属性 ActuatorMode 的四个取值。
enum class ActuatorMode :uint8_t { Idle, Load, Dump, Alarm };

// 契约 2.8 的 EdgePolicy：三个参数整体替换。上电默认三项全开、限速 100%。
struct EdgePolicy {
    bool autoHeadlight = true;
    bool autoFan = true;
    uint8_t speedLimitPct = 100;
};

// 一次 DHT11 采样。valid=false 表示校验失败，核心保持上一次有效值。
struct ClimateSample {
    bool valid = false;
    int16_t tempDeciC = 0;  // 十分之一摄氏度
    uint8_t humidityPct = 0;
};

// 命令回执的 result_code，含义见契约 2.3。
enum class ResultCode :uint8_t { Executed = 0, Invalid = 1, Rejected = 2 };

// onCommand() 的返回值，供链路层写日志；回执报文本身经端口下发。
struct CommandOutcome {
    std::string_view commandName;  // 报文里不是五条命令之一时为空
    ResultCode code = ResultCode::Invalid;
};

class TruckCore {
public:
    explicit TruckCore(HardwarePort &port);

    // 上电：输出全部为零、动力锁定、只有锁定灯亮、氛围灯按 v0.1 自动流水。
    void init(uint32_t nowMs);

private:
    // 由状态推导执行器输出，有变化时才下发。
    void refreshOutputs();

    HardwarePort &port_;
    ActuatorOutputs published_;
    uint32_t now_ = 0;
    bool motorArmed_ = false;
    bool ambientOn_ = true;
};

}  // namespace smartmine
