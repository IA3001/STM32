#pragma once

// 矿卡车端核心：安全锁、运动看门狗、SafetyHold、边缘自治策略，以及 MQTT 命令和 CAN 帧
// 的编解码。只依赖 C++ 标准库的 <cstdint>/<string_view>/<cstdio>，不包含 HAL 或 CMSIS 头，
// 因此同一份源码既交叉编译进固件，也在宿主机上被 CTest 直接运行。

#include "core/can_protocol.hpp"
#include "core/commands.hpp"
#include "core/hardware_port.hpp"

#include <cstddef>
#include <cstdint>
#include <string_view>

namespace smartmine {

// 一次 DHT11 采样。valid=false 表示校验失败，核心保持上一次有效值。
struct ClimateSample {
    bool valid = false;
    int16_t tempDeciC = 0;  // 十分之一摄氏度
    uint8_t humidityPct = 0;
};

// 旧版带 duration_ms 的运动命令仍使用此看门狗。省略 duration_ms 的平板命令为锁存速度模式。
constexpr uint32_t kMotionWatchdogMs = 500;
// Space for the current heartbeat and both compatibility lines at full counter width.
constexpr std::size_t kCanHeartbeatCapacity = 608;
// 蜂鸣器脉冲（契约 4.1）：响 200 ms、停 300 ms，循环。
constexpr uint32_t kBeeperPeriodMs = 500;
constexpr uint32_t kBeeperOnMs = 200;
// 前照灯滞回阈值（契约 4.2）：LightPct 不高于 30 点亮，不低于 40 熄灭。
constexpr uint8_t kHeadlightOnPct = 30;
constexpr uint8_t kHeadlightOffPct = 40;
// 风扇曲线（契约 4.2）：30.0 °C 起转，45.0 °C 满速，之间线性；单位是十分之一摄氏度。
constexpr int16_t kFanStartDeciC = 300;
constexpr int16_t kFanFullDeciC = 450;

class TruckCore {
public:
    explicit TruckCore(HardwarePort &port);

    // 上电：输出全部为零、动力锁定、只有锁定灯亮、氛围灯按 v0.1 自动流水。
    void init(uint32_t nowMs, bool managedDrive = false, uint32_t driveEpoch = 0);

    // 主循环每轮调用：推进与时间有关的规则（看门狗等到期归零等）。
    void tick(uint32_t nowMs);

    // 光敏亮度百分比，0 最暗、100 最亮。
    void onLightSample(uint8_t lightPct, uint32_t nowMs);

    // 一次 DHT11 采样；校验失败的采样不改变温度和湿度。
    void onClimateSample(const ClimateSample &sample, uint32_t nowMs);

    // 处理一条 IoTDA 命令载荷：校验、生效并经端口下发回执。两个视图只在调用期间有效。
    CommandOutcome onCommand(std::string_view requestId, std::string_view json, uint32_t nowMs);

    // 验证并原子执行整帧；返回 true 表示可记入该帧的业务回读计数。
    bool onCanFrame(const CanFrame &frame, uint32_t nowMs);
    void reportCanHeartbeat() const;

    // 上报当前快照。由链路适配器在订阅成功时和在线期间调用。
    void reportProperties(uint32_t nowMs);
    void setCloudSubscribed(bool subscribed, uint32_t nowMs);

private:
    // 把已校验的命令作用到状态上，返回 Executed 或 Rejected。
    ResultCode applyCommand(const Command &command, uint32_t nowMs, bool driveAuthorized = false);
    ResultCode applyDrive(const DriveRequest &request);
    void lockDrive();
    bool alarmTestActive() const;
    std::string_view driveLease() const;
    size_t formatDriveReceipt(DriveAction action);
    void publishCommandVoiceFeedback(const Command &command, ResultCode result, bool safetyHoldBefore,
                                     std::string_view requestId);
    bool rememberVoiceRequest(std::string_view requestId);
    // 推进与时间有关的规则。
    void runTimers();
    // 边缘自治：按策略、光照和温度更新前照灯与风扇。
    void applyEdgeRules();
    // 由状态推导执行器输出，有变化时才下发。
    void refreshOutputs();

    HardwarePort &port_;
    ActuatorOutputs published_;
    uint32_t now_ = 0;
    bool motorArmed_ = false;
    bool ambientOn_ = true;
    bool safetyHold_ = false;
    bool cloudSubscribed_ = false;
    ActuatorMode actuatorMode_ = ActuatorMode::Idle;
    bool alarm_ = false;
    // Manual mute keeps ALARM mode and SafetyHold latched.
    bool alarmMuted_ = false;
    uint32_t alarmStartedAt_ = 0;
    bool buzzerEnabled_ = false;
    uint32_t buzzerStartedAt_ = 0;
    int throttle_ = 0;
    int steer_ = 0;
    bool motionActive_ = false;
    uint32_t motionDeadline_ = 0;
    EdgePolicy policy_;
    uint8_t lightPct_ = 100;  // 取得第一个采样前按明亮处理
    bool headlightOn_ = false;
    bool hasClimate_ = false;  // 取得第一个有效采样前不上报温湿度
    int16_t tempDeciC_ = 0;
    uint8_t humidityPct_ = 0;
    uint8_t fanPct_ = 0;
    uint32_t canRx_ = 0;
    uint32_t ambientCommands_ = 0;
    uint32_t motorCommands_ = 0;
    uint32_t actuatorCommands_ = 0;
    uint32_t buzzerCommands_ = 0;
    CanFrame lastAmbient_;
    CanFrame lastFrame_;
    bool managedDrive_ = false;
    uint32_t driveEpoch_ = 0;
    uint32_t driveGeneration_ = 0;
    uint32_t driveSeq_ = 0;
    uint32_t driveDeadline_ = 0;
    DriveOwner driveOwner_ = DriveOwner::None;
    char driveLease_[36]{};
    static constexpr size_t kVoiceRequestCacheSize = 16;
    static constexpr size_t kVoiceRequestIdCapacity = 64;
    char voiceRequestIds_[kVoiceRequestCacheSize][kVoiceRequestIdCapacity]{};
    uint8_t voiceRequestLengths_[kVoiceRequestCacheSize]{};
    size_t voiceRequestNext_ = 0;
    char receipt_[352];
};

}  // namespace smartmine
