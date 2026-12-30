#pragma once

// SmartCockpit 下行命令的校验与回执序列化，规则见契约 2。
// CAN 帧（契约 3）解码后也产出同一个 Command，和 MQTT 命令进入同一状态机。

#include "core/drive_control.hpp"

#include <cstdint>
#include <string_view>

namespace smartmine {

// 装卸动作模式，属性 ActuatorMode 的四个取值。
enum class ActuatorMode : uint8_t { Idle = 0, Load = 1, Dump = 2, Alarm = 3 };

// 命令回执的 result_code，含义见契约 2.3。
enum class ResultCode :uint8_t { Executed = 0, Invalid = 1, Rejected = 2 };

enum class CommandKind :uint8_t {
    AmbientStrip, CarEnable, VehicleMotion, ActuatorAction, EdgePolicy, BuzzerControl, DriveControl,
};

// 契约 2.8 的 EdgePolicy：三个参数整体替换。上电默认三项全开、限速 100%。
struct EdgePolicy {
    bool autoHeadlight = true;
    bool autoFan = true;
    uint8_t speedLimitPct = 100;
};

// 一条已通过校验的控制输入。每种命令只用到自己的字段。
struct Command {
    CommandKind kind = CommandKind::AmbientStrip;
    bool on = false;         // AmbientStrip
    bool armed = false;      // CarEnable
    int throttle = 0;        // VehicleMotion，-100..100
    int steer = 0;           // VehicleMotion，-100..100
    int durationMs = 0;      // VehicleMotion，兼容短时模式；0 表示锁存速度直到下一条命令
    ActuatorMode mode = ActuatorMode::Idle;  // ActuatorAction
    bool alarm = false;      // ActuatorAction
    EdgePolicy policy;       // EdgePolicy
    DriveRequest drive;
    bool buzzerEnabled = false;  // BuzzerControl
};

// onCommand() 的返回值，供链路层写日志；回执报文本身经端口下发。
struct CommandOutcome {
    std::string_view commandName;  // 无法识别命令时为空
    ResultCode code = ResultCode::Invalid;
    bool ambientOn = false;  // 仅 AmbientStrip 执行成功时用于兼容原串口日志
};

// 按契约 2.3 的四条规则校验一条 MQTT 命令载荷。通过时填充 command 并返回 true。
bool parseCommand(std::string_view json, Command &command);

// 命令名，指向静态文本，可长期保存。
std::string_view commandName(CommandKind kind);
std::string_view modeName(ActuatorMode mode);

// 回执序列化：result_code 为 0 时回显入参，否则只有 result_code。
// 返回写入的长度；缓冲区不足时返回 0。
size_t formatReceipt(const Command &command, ResultCode code, char *out, size_t capacity);

}  // namespace smartmine
