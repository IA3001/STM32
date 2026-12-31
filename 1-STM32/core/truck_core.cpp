#include "core/truck_core.hpp"

#include <cstdio>
#include <cstring>
#include <limits>

namespace smartmine {

namespace {

int clamp(int value, int low, int high)
{
    return value < low ? low : (value > high ? high : value);
}

// 毫秒计时对 32 位回绕安全：now 不早于 deadline 时为 true。
bool reached(uint32_t now, uint32_t deadline)
{
    return static_cast<int32_t>(now - deadline) >= 0;
}

// 风扇曲线（契约 4.2）：FanPct = round(100 × (Temp − 30.0) / 15.0)，两端截到 0 和 100。
// 温度用十分之一摄氏度的整数运算：先乘 2 再加分母的一半，使恰好一半时向上取整。
uint8_t fanCurve(int16_t tempDeciC)
{
    if (tempDeciC <= kFanStartDeciC) {
        return 0;
    }
    if (tempDeciC >= kFanFullDeciC) {
        return 100;
    }
    const int span = kFanFullDeciC - kFanStartDeciC;
    const int scaled = (tempDeciC - kFanStartDeciC) * 100;
    return static_cast<uint8_t>((2 * scaled + span) / (2 * span));
}

// 把带符号百分比裁剪到 ±limit 后变成轮子输出；0 表示滑行（PWM 与方向脚全低）。
WheelOutput toWheel(int signedPct, int limit)
{
    signedPct = clamp(signedPct, -limit, limit);
    WheelOutput wheel;
    if (signedPct > 0) {
        wheel.direction = Direction::Forward;
        wheel.powerPct = static_cast<uint8_t>(signedPct);
    } else if (signedPct < 0) {
        wheel.direction = Direction::Reverse;
        wheel.powerPct = static_cast<uint8_t>(-signedPct);
    }
    return wheel;
}

// 最长八个数据字节：8 位 ID、#、16 位数据、NUL。
void frameText(const CanFrame &frame, char (&text)[26])
{
    if (frame.size == 0) {
        std::snprintf(text, sizeof(text), "none");
        return;
    }
    std::snprintf(text, sizeof(text), "%08lX#", static_cast<unsigned long>(frame.id));
    for (unsigned i = 0; i < frame.size; ++i) {
        std::snprintf(text + 9 + 2 * i, 3, "%02X", static_cast<unsigned>(frame.data[i]));
    }
}

int signedWheelPower(const WheelOutput &wheel)
{
    return wheel.direction == Direction::Reverse
        ? -static_cast<int>(wheel.powerPct)
        : static_cast<int>(wheel.powerPct);
}

}  // 匿名命名空间

TruckCore::TruckCore(HardwarePort &port)
    : port_(port)
{
}

void TruckCore::init(uint32_t nowMs, bool managedDrive, uint32_t driveEpoch)
{
    now_ = nowMs;
    managedDrive_ = managedDrive;
    driveEpoch_ = driveEpoch;
    refreshOutputs();
}

void TruckCore::tick(uint32_t nowMs)
{
    now_ = nowMs;
    runTimers();
    refreshOutputs();
}

void TruckCore::onLightSample(uint8_t lightPct, uint32_t nowMs)
{
    now_ = nowMs;
    runTimers();
    lightPct_ = lightPct <= 100 ? lightPct : 100;
    applyEdgeRules();
    refreshOutputs();
}

void TruckCore::onClimateSample(const ClimateSample &sample, uint32_t nowMs)
{
    now_ = nowMs;
    runTimers();
    if (sample.valid && sample.tempDeciC >= -200 && sample.tempDeciC <= 800 && sample.humidityPct <= 100) {
        hasClimate_ = true;
        tempDeciC_ = sample.tempDeciC;
        humidityPct_ = sample.humidityPct;
        applyEdgeRules();
    }
    refreshOutputs();  // 无效采样仍须落实独立的看门狗和蜂鸣器计时
}

// 边缘自治规则。策略关闭的那一项保持当时的输出不变。
void TruckCore::applyEdgeRules()
{
    if (policy_.autoHeadlight) {
        // 滞回：不高于 30 点亮，不低于 40 熄灭，两者之间保持。
        if (lightPct_ <= kHeadlightOnPct) {
            headlightOn_ = true;
        } else if (lightPct_ >= kHeadlightOffPct) {
            headlightOn_ = false;
        }
    }
    if (policy_.autoFan) {
        fanPct_ = fanCurve(tempDeciC_);
    }
}

void TruckCore::runTimers()
{
    if (motionActive_ && motionDeadline_ != 0 && reached(now_, motionDeadline_)) {
        motionActive_ = false;  // 看门狗到期：油门和转向归零，MotorArmed 不变
    }
    if (driveOwner_ != DriveOwner::None && reached(now_, driveDeadline_)) {
        lockDrive();
    }
}

CommandOutcome TruckCore::onCommand(std::string_view requestId, std::string_view json, uint32_t nowMs)
{
    now_ = nowMs;
    runTimers();
    const bool safetyHoldBefore = safetyHold_;
    CommandOutcome outcome;
    Command command;
    if (!parseCommand(json, command)) {
        outcome.code = ResultCode::Invalid;
    } else {
        outcome.commandName = commandName(command.kind);
        outcome.code = applyCommand(command, nowMs);
        outcome.ambientOn = command.on;
    }
    refreshOutputs();
    const size_t length = command.kind == CommandKind::DriveControl && outcome.code == ResultCode::Executed
        ? formatDriveReceipt(command.drive.action)
        : formatReceipt(command, outcome.code, receipt_, sizeof(receipt_));
    if (length != 0) {
        port_.publishCommandResult(requestId, std::string_view(receipt_, length));
    }
    publishCommandVoiceFeedback(command, outcome.code, safetyHoldBefore, requestId);
    if (managedDrive_ && outcome.code == ResultCode::Executed &&
        ((command.kind == CommandKind::DriveControl && (command.drive.action == DriveAction::Grant ||
            command.drive.action == DriveAction::Revoke || command.drive.action == DriveAction::ClearHold)) ||
         (command.kind == CommandKind::CarEnable && !command.armed))) {
        reportProperties(nowMs);
    }
    return outcome;
}

bool TruckCore::onCanFrame(const CanFrame &frame, uint32_t nowMs)
{
    ++canRx_;
    const bool safetyHoldBefore = safetyHold_;
    if (managedDrive_) {
        tick(nowMs);
    }
    Command command;
    if (const auto ambient = decodeAmbientCan(frame)) {
        command.kind = CommandKind::AmbientStrip;
        ++ambientCommands_;
        lastAmbient_ = frame;
        command.on = ambient->on;
        if (applyCommand(command, nowMs) != ResultCode::Executed) {
            return false;
        }
        port_.publishVoiceFeedback(command.on ? VoiceFeedbackMessage::AmbientEnabled
                                              : VoiceFeedbackMessage::AmbientDisabled);
    } else if (const auto motor = decodeMotorCan(frame); motor && (!safetyHold_ || (managedDrive_ && motor->action == MotorCanAction::Lock))) {
        if (motor->action != MotorCanAction::MotionOnly) {
            command.kind = CommandKind::CarEnable;
            command.armed = motor->action == MotorCanAction::UnlockAndMove;
            if (applyCommand(command, nowMs) != ResultCode::Executed) {
                return false;
            }
        }
        if (motor->action != MotorCanAction::Lock) {
            command.kind = CommandKind::VehicleMotion;
            command.throttle = motor->throttle;
            command.steer = motor->steer;
            command.durationMs = motor->ttl100ms * 100;
            if (applyCommand(command, nowMs) != ResultCode::Executed) {
                return false;
            }
        }
        ++motorCommands_;
    } else if (const auto actuator = decodeActuatorCan(frame)) {
        command.kind = CommandKind::ActuatorAction;
        command.mode = actuator->mode;
        command.alarm = actuator->alarm;
        if (applyCommand(command, nowMs) != ResultCode::Executed) {
            return false;
        }
        ++actuatorCommands_;
        policy_.speedLimitPct = static_cast<uint8_t>(actuator->speedLimitPct);
    } else if (const auto buzzer = decodeBuzzerCan(frame)) {
        command.kind = CommandKind::BuzzerControl;
        command.buzzerEnabled = buzzer->enabled;
        applyCommand(command, nowMs);
        ++buzzerCommands_;
    } else {
        return false;
    }
    lastFrame_ = frame;
    tick(nowMs);
    if (safetyHold_ != safetyHoldBefore) {
        port_.publishVoiceFeedback(safetyHold_ ? VoiceFeedbackMessage::SafetyHoldEntered
                                               : VoiceFeedbackMessage::SafetyHoldCleared);
    }
    return true;
}

void TruckCore::publishCommandVoiceFeedback(const Command &command, ResultCode result, bool safetyHoldBefore,
                                            std::string_view requestId)
{
    // Drive status reads and lease renewals are maintenance traffic generated by
    // the Android and Vue control panels. They must stay silent while a control
    // screen is open, otherwise polling repeats the control-applied prompt.
    if (command.kind == CommandKind::DriveControl &&
        (command.drive.action == DriveAction::Status || command.drive.action == DriveAction::Renew ||
         (command.drive.action == DriveAction::Move && result == ResultCode::Executed))) {
        return;
    }

    VoiceFeedbackMessage message = VoiceFeedbackMessage::CommandRejected;
    if (safetyHold_ != safetyHoldBefore) {
        message = safetyHold_ ? VoiceFeedbackMessage::SafetyHoldEntered
                              : VoiceFeedbackMessage::SafetyHoldCleared;
    } else if (result != ResultCode::Executed) {
        message = VoiceFeedbackMessage::CommandRejected;
    } else {
        switch (command.kind) {
        case CommandKind::CarEnable:
            message = command.armed ? VoiceFeedbackMessage::MotorUnlocked : VoiceFeedbackMessage::MotorLocked;
            break;
        case CommandKind::AmbientStrip:
            message = command.on ? VoiceFeedbackMessage::AmbientEnabled : VoiceFeedbackMessage::AmbientDisabled;
            break;
        case CommandKind::ActuatorAction:
            if (command.mode == ActuatorMode::Load) {
                message = VoiceFeedbackMessage::LoadingStarted;
            } else if (command.mode == ActuatorMode::Dump) {
                message = VoiceFeedbackMessage::DumpingStarted;
            } else if (command.mode == ActuatorMode::Idle) {
                message = VoiceFeedbackMessage::ActuatorStopped;
            } else {
                return;
            }
            break;
        case CommandKind::EdgePolicy:
            message = VoiceFeedbackMessage::EdgePolicyUpdated;
            break;
        case CommandKind::BuzzerControl:
            message = command.buzzerEnabled ? VoiceFeedbackMessage::BuzzerEnabled
                                            : VoiceFeedbackMessage::BuzzerDisabled;
            break;
        case CommandKind::DriveControl:
            message = VoiceFeedbackMessage::DriveControlApplied;
            break;
        case CommandKind::VehicleMotion:
            // Motion commands can arrive several times per second. Rejections
            // are reported above, while successful keepalive frames stay silent.
            return;
        }
    }

    if (!rememberVoiceRequest(requestId)) {
        port_.publishVoiceFeedback(message);
    }
}

bool TruckCore::rememberVoiceRequest(std::string_view requestId)
{
    if (requestId.empty() || requestId.size() > kVoiceRequestIdCapacity) {
        return false;
    }

    const auto length = static_cast<uint8_t>(requestId.size());
    for (size_t i = 0; i < kVoiceRequestCacheSize; ++i) {
        if (voiceRequestLengths_[i] == length &&
            std::memcmp(voiceRequestIds_[i], requestId.data(), requestId.size()) == 0) {
            return true;
        }
    }

    std::memcpy(voiceRequestIds_[voiceRequestNext_], requestId.data(), requestId.size());
    voiceRequestLengths_[voiceRequestNext_] = length;
    voiceRequestNext_ = (voiceRequestNext_ + 1) % kVoiceRequestCacheSize;
    return false;
}

void TruckCore::reportCanHeartbeat() const
{
    char ambient[26];
    char last[26];
    frameText(lastAmbient_, ambient);
    frameText(lastFrame_, last);
    char detailed[224];
    const int detailLength = std::snprintf(detailed, sizeof(detailed),
        "heartbeat can_rx=%lu ambient_cmds=%lu motor_cmds=%lu actuator_cmds=%lu alarm=%u last_frame=%s "
        "motor_armed=%u safety_hold=%u left=%d right=%d beeper=%u mode=%.*s motion_only=1",
        static_cast<unsigned long>(canRx_), static_cast<unsigned long>(ambientCommands_),
        static_cast<unsigned long>(motorCommands_), static_cast<unsigned long>(actuatorCommands_),
        alarm_ ? 1u : 0u, last, motorArmed_ ? 1u : 0u, safetyHold_ ? 1u : 0u,
        signedWheelPower(published_.leftWheel), signedWheelPower(published_.rightWheel),
        published_.beeperOn ? 1u : 0u,
        static_cast<int>(modeName(actuatorMode_).size()), modeName(actuatorMode_).data());
    if (detailLength <= 0 || static_cast<size_t>(detailLength) >= sizeof(detailed)) {
        return;
    }

    // Keep the earlier full-line parsers working. Emit the newest format before the
    // v0.2 compatibility line so current tools normally receive all fields immediately.
    char heartbeat[kCanHeartbeatCapacity];
    const int length = std::snprintf(heartbeat, sizeof(heartbeat),
        "heartbeat can_rx=%lu ambient_cmds=%lu last_ambient=%s\r\n"
        "%s buzzer_cmds=%lu buzzer_enabled=%u buzzer_active=%u buzzer_alarm_active=%u\r\n"
        "%s\r\n",
        static_cast<unsigned long>(canRx_), static_cast<unsigned long>(ambientCommands_), ambient, detailed,
        static_cast<unsigned long>(buzzerCommands_), buzzerEnabled_ ? 1u : 0u,
        buzzerEnabled_ || (alarm_ && !alarmMuted_) ? 1u : 0u, alarm_ ? 1u : 0u, detailed);
    if (length > 0 && static_cast<size_t>(length) < sizeof(heartbeat)) {
        port_.log(std::string_view(heartbeat, static_cast<size_t>(length)));
    }
}

void TruckCore::setCloudSubscribed(bool subscribed, uint32_t nowMs)
{
    if (managedDrive_ && cloudSubscribed_ && !subscribed) {
        lockDrive();
    }
    cloudSubscribed_ = subscribed;
    tick(nowMs);
}

void TruckCore::reportProperties(uint32_t nowMs)
{
    tick(nowMs);
    char climate[32] = {};
    if (hasClimate_) {
        // 固定一位小数，不依赖浮点 printf 或区域设置；-0.5 也要保留负号。
        const int magnitude = tempDeciC_ < 0 ? -static_cast<int>(tempDeciC_) : tempDeciC_;
        std::snprintf(climate, sizeof(climate), "\"Temp\":%s%d.%d,\"Humi\":%d,",
                      tempDeciC_ < 0 ? "-" : "", magnitude / 10, magnitude % 10, humidityPct_);
    }
    const int speed = motorArmed_ && motionActive_ ? clamp(throttle_, -policy_.speedLimitPct, policy_.speedLimitPct) : 0;
    const std::string_view mode = modeName(actuatorMode_);
    char drive[192] = {};
    if (managedDrive_ && driveEpoch_) {
        const auto lease = driveLease();
        std::snprintf(drive, sizeof(drive),
            "\"DriveOwner\":\"%s\",\"DriveBootEpoch\":\"%lu\",\"DriveLeaseId\":\"%.*s\","
            "\"DriveGeneration\":%lu,\"DriveSeq\":%lu,",
            driveOwnerName(driveOwner_), static_cast<unsigned long>(driveEpoch_),
            static_cast<int>(lease.size()), lease.data(),
            static_cast<unsigned long>(driveGeneration_), static_cast<unsigned long>(driveSeq_));
    }
    char report[512];
    const int length = std::snprintf(report, sizeof(report),
        "{\"services\":[{\"service_id\":\"SmartCockpit\",\"properties\":{%s%s"
        "\"LightPct\":%d,\"AmbientOn\":%s,\"MotorArmed\":%s,\"SpeedPct\":%d,\"FanPct\":%d,"
        "\"ActuatorMode\":\"%.*s\",\"SafetyHold\":%s,\"LampMask\":%d,"
        "\"BuzzerEnabled\":%s,\"BuzzerActive\":%s,\"BuzzerAlarmActive\":%s}}]}",
        climate, drive, lightPct_, ambientOn_ ? "true" : "false", motorArmed_ ? "true" : "false",
        speed, published_.fan.powerPct, static_cast<int>(mode.size()), mode.data(),
        safetyHold_ ? "true" : "false", published_.lampMask,
        buzzerEnabled_ ? "true" : "false", buzzerEnabled_ || (alarm_ && !alarmMuted_) ? "true" : "false",
        alarm_ ? "true" : "false");
    if (length > 0 && static_cast<size_t>(length) < sizeof(report)) {
        port_.publishProperties(std::string_view(report, static_cast<size_t>(length)));
    }
}

void TruckCore::lockDrive()
{
    motorArmed_ = false;
    motionActive_ = false;
    driveOwner_ = DriveOwner::None;
    if (managedDrive_) {
        if (driveGeneration_ == std::numeric_limits<uint32_t>::max()) {
            driveEpoch_ = 0;
        } else {
            ++driveGeneration_;
        }
    }
}

std::string_view TruckCore::driveLease() const
{
    return {driveLease_, driveOwner_ == DriveOwner::None ? 0u : sizeof(driveLease_)};
}

size_t TruckCore::formatDriveReceipt(DriveAction action)
{
    const auto actionName = driveActionName(action);
    const auto lease = driveLease();
    const int length = std::snprintf(receipt_, sizeof(receipt_),
        "{\"result_code\":0,\"paras\":{\"action\":\"%.*s\",\"boot_epoch\":\"%lu\",\"uptime_ms\":%lu,"
        "\"generation\":%lu,\"last_seq\":%lu,\"owner\":\"%s\",\"lease_id\":\"%.*s\","
        "\"MotorArmed\":%s,\"SafetyHold\":%s,\"left\":%d,\"right\":%d,\"lease_ms\":%lu}}",
        static_cast<int>(actionName.size()), actionName.data(), static_cast<unsigned long>(driveEpoch_),
        static_cast<unsigned long>(now_), static_cast<unsigned long>(driveGeneration_),
        static_cast<unsigned long>(driveSeq_), driveOwnerName(driveOwner_), static_cast<int>(lease.size()),
        lease.data(), motorArmed_ ? "true" : "false", safetyHold_ ? "true" : "false",
        signedWheelPower(published_.leftWheel), signedWheelPower(published_.rightWheel),
        static_cast<unsigned long>(kDriveLeaseMs));
    return length > 0 && static_cast<size_t>(length) < sizeof(receipt_) ? static_cast<size_t>(length) : 0;
}

ResultCode TruckCore::applyDrive(const DriveRequest &request)
{
    if (!managedDrive_ || !driveEpoch_ || !cloudSubscribed_) {
        return ResultCode::Rejected;
    }
    if (request.action == DriveAction::Status) {
        return ResultCode::Executed;
    }
    const uint32_t timeLeft = request.validUntilMs - now_;
    if (request.epoch != driveEpoch_ || request.generation != driveGeneration_ ||
        request.seq <= driveSeq_ || timeLeft == 0 || timeLeft > kDriveWindowMs) {
        return ResultCode::Rejected;
    }
    if (request.action == DriveAction::Revoke) {
        driveSeq_ = request.seq;
        lockDrive();
        return ResultCode::Executed;
    }
    if (request.action == DriveAction::ClearHold && driveOwner_ == DriveOwner::None && !motorArmed_) {
        Command clear;
        clear.kind = CommandKind::ActuatorAction;
        driveSeq_ = request.seq;
        lockDrive();
        return applyCommand(clear, now_, true);
    }
    if (safetyHold_) {
        return ResultCode::Rejected;
    }
    if (request.action == DriveAction::Grant) {
        if (driveOwner_ != DriveOwner::None || motorArmed_ || !port_.motorReady()) {
            return ResultCode::Rejected;
        }
        driveOwner_ = request.owner;
        std::memcpy(driveLease_, request.lease.data(), sizeof(driveLease_));
        driveDeadline_ = now_ + kDriveLeaseMs;
        driveSeq_ = request.seq;
        return ResultCode::Executed;
    }
    if (driveOwner_ == DriveOwner::None || request.lease != driveLease()) {
        return ResultCode::Rejected;
    }
    Command command;
    ResultCode result;
    switch (request.action) {
    case DriveAction::Arm:
        command.kind = CommandKind::CarEnable;
        command.armed = true;
        result = applyCommand(command, now_, true);
        break;
    case DriveAction::Move:
        command.kind = CommandKind::VehicleMotion;
        command.throttle = request.throttle;
        command.steer = request.steer;
        command.durationMs = request.durationMs;
        result = applyCommand(command, now_, true);
        if (result == ResultCode::Executed && reached(motionDeadline_, driveDeadline_)) {
            motionDeadline_ = driveDeadline_;
        }
        break;
    case DriveAction::Renew:
        result = ResultCode::Executed;
        break;
    default: return ResultCode::Rejected;
    }
    if (result == ResultCode::Executed) {
        driveSeq_ = request.seq;
        driveDeadline_ = now_ + kDriveLeaseMs;
    }
    return result;
}

bool TruckCore::alarmTestActive() const
{
    return managedDrive_ && actuatorMode_ == ActuatorMode::Idle && alarm_;
}

ResultCode TruckCore::applyCommand(const Command &command, uint32_t nowMs, bool driveAuthorized)
{
    switch (command.kind) {
    case CommandKind::CarEnable:
        if (command.armed && (safetyHold_ || alarmTestActive() || !port_.motorReady() || (managedDrive_ && !driveAuthorized))) {
            return ResultCode::Rejected;
        }
        motorArmed_ = command.armed;
        if (!motorArmed_) {
            lockDrive();
        }
        return ResultCode::Executed;
    case CommandKind::VehicleMotion: {
        if (managedDrive_ && !driveAuthorized) {
            if (command.throttle || command.steer) {
                return ResultCode::Rejected;
            }
            lockDrive();
            return ResultCode::Executed;
        }
        if (!motorArmed_) {
            return ResultCode::Rejected;  // 锁定或 SafetyHold 时入参合法也拒绝
        }
        throttle_ = command.throttle;
        steer_ = command.steer;
        // duration_ms is an old compatibility mode. A tablet command omits it,
        // which keeps the requested velocity latched until a new value or stop.
        if (command.durationMs == 0) {
            motionDeadline_ = 0;
        } else {
            const uint32_t duration = static_cast<uint32_t>(command.durationMs);
            motionDeadline_ = nowMs + (duration < kMotionWatchdogMs ? duration : kMotionWatchdogMs);
        }
        motionActive_ = true;
        return ResultCode::Executed;
    }
    case CommandKind::DriveControl:
        return applyDrive(command.drive);
    case CommandKind::ActuatorAction:
        if (managedDrive_ && safetyHold_ && command.mode != ActuatorMode::Alarm && !driveAuthorized) {
            return ResultCode::Rejected;
        }
        // 受控台架的 IDLE + 鸣响只用于停车自检。安全事件仍走 ALARM 并锁存。
        if (managedDrive_ && command.mode == ActuatorMode::Idle && command.alarm &&
            (motorArmed_ || actuatorMode_ != ActuatorMode::Idle)) {
            return ResultCode::Rejected;
        }
        actuatorMode_ = command.mode;
        if (command.alarm && !alarm_) {
            alarmStartedAt_ = nowMs;  // 重复下发同一条命令幂等，不重启脉冲相位
        }
        if (command.alarm) {
            alarmMuted_ = false;
        }
        alarm_ = command.alarm;
        if (command.mode == ActuatorMode::Alarm) {
            safetyHold_ = true;  // 锁存：切断动力，直到把 mode 切出 ALARM
            lockDrive();
        } else {
            safetyHold_ = false;
            alarmMuted_ = false;
        }
        return ResultCode::Executed;
    case CommandKind::BuzzerControl:
        if (command.buzzerEnabled && !buzzerEnabled_) {
            buzzerStartedAt_ = nowMs;
        }
        buzzerEnabled_ = command.buzzerEnabled;
        if (!command.buzzerEnabled && alarm_ && safetyHold_) {
            // 静音告警输出，不解除 ALARM 模式或 SafetyHold。
            alarmMuted_ = true;
        }
        return ResultCode::Executed;
    case CommandKind::AmbientStrip:
        ambientOn_ = command.on;
        return ResultCode::Executed;
    case CommandKind::EdgePolicy:
        policy_ = command.policy;  // 整体替换，立即作用于正在进行的运动和当前的传感器读数
        applyEdgeRules();
        return ResultCode::Executed;
    }
    return ResultCode::Invalid;
}

// 由当前状态推导全部执行器输出；与上次下发的快照不同时才调用端口。
void TruckCore::refreshOutputs()
{
    ActuatorOutputs outputs;
    outputs.lampMask = motorArmed_ ? 0 : static_cast<uint8_t>(Lamp::Lock);
    if (headlightOn_) {
        outputs.lampMask |= static_cast<uint8_t>(Lamp::Headlight);
    }
    if (actuatorMode_ == ActuatorMode::Load || actuatorMode_ == ActuatorMode::Dump) {
        outputs.lampMask |= static_cast<uint8_t>(Lamp::Load);
    }
    if (cloudSubscribed_) {
        outputs.lampMask |= static_cast<uint8_t>(Lamp::Cloud);
    }
    outputs.fan.powerPct = fanPct_;
    if (fanPct_ > 0) {
        outputs.lampMask |= static_cast<uint8_t>(Lamp::Fan);
    }
    // 执行器告警优先使用原有脉冲相位，手动关闭可在联锁期间静音告警输出。
    const uint32_t buzzerPhaseStart = alarm_ ? alarmStartedAt_ : buzzerStartedAt_;
    const bool alarmSoundRequested = alarm_ && !alarmMuted_;
    outputs.beeperOn = (alarmSoundRequested || buzzerEnabled_) &&
                       (now_ - buzzerPhaseStart) % kBeeperPeriodMs < kBeeperOnMs;
    // 告警且鸣响时五对灯全亮并暂停流水，其余时候跟随 AmbientOn 开关。
    if ((alarm_ && actuatorMode_ == ActuatorMode::Alarm) || alarmTestActive()) {
        outputs.ambient = AmbientMode::HoldAllOn;
    } else {
        outputs.ambient = ambientOn_ ? AmbientMode::Flow : AmbientMode::Off;
    }
    const int limit = policy_.speedLimitPct;
    if (motorArmed_ && motionActive_) {
        // 契约 4.4：左轮 = SpeedPct + steer，右轮 = SpeedPct − steer，各自再裁剪到限速。
        const int speedPct = clamp(throttle_, -limit, limit);
        outputs.leftWheel = toWheel(speedPct + steer_, limit);
        outputs.rightWheel = toWheel(speedPct - steer_, limit);
        if (outputs.leftWheel.powerPct != 0 || outputs.rightWheel.powerPct != 0) {
            outputs.wheelDeadlineMs = motionDeadline_;
        }
    }
    if (outputs != published_) {
        published_ = outputs;
        port_.applyOutputs(outputs);
    }
}

}  // namespace smartmine
