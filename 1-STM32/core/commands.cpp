#include "core/commands.hpp"

#include "core/json.hpp"

#include <cstdio>

namespace smartmine {

namespace {

using json::Member;
using json::Object;
using json::Type;

// paras 里恰好一个布尔参数，键名为 key。
bool parseBoolParas(std::string_view paras, std::string_view key, bool &value)
{
    Object object(paras);
    Member member;
    if (!object.next(member) || member.key != key ||
        (member.type != Type::True && member.type != Type::False)) {
        return false;
    }
    value = member.type == Type::True;
    return !object.next(member);
}

bool parseCarEnable(std::string_view paras, Command &command)
{
    return parseBoolParas(paras, "armed", command.armed);
}

bool parseAmbientStrip(std::string_view paras, Command &command)
{
    return parseBoolParas(paras, "on", command.on);
}

bool parseBuzzerControl(std::string_view paras, Command &command)
{
    return parseBoolParas(paras, "enabled", command.buzzerEnabled);
}

bool parseVehicleMotion(std::string_view paras, Command &command)
{
    // duration_ms is retained for old callers.  Omitting it selects the
    // stateful mode used by the tablet: throttle and steer stay latched until
    // another motion command (normally the explicit zero-speed stop) arrives.
    Object object(paras);
    Member member;
    bool haveThrottle = false;
    bool haveSteer = false;
    bool haveDuration = false;
    while (object.next(member)) {
        int value = 0;
        if (member.type != Type::Number || !json::parseInt(member.raw, value)) {
            return false;
        }
        if (member.key == "throttle" && !haveThrottle && value >= -100 && value <= 100) {
            haveThrottle = true;
            command.throttle = value;
        } else if (member.key == "steer" && !haveSteer && value >= -100 && value <= 100) {
            haveSteer = true;
            command.steer = value;
        } else if (member.key == "duration_ms" && !haveDuration && value >= 100 && value <= 2000) {
            haveDuration = true;
            command.durationMs = value;
        } else {
            return false;
        }
    }
    return haveThrottle && haveSteer;
}

struct ModeName {
    std::string_view name;
    ActuatorMode mode;
};

constexpr ModeName kModeNames[] = {
    {"IDLE", ActuatorMode::Idle},
    {"LOAD", ActuatorMode::Load},
    {"DUMP", ActuatorMode::Dump},
    {"ALARM", ActuatorMode::Alarm},
};

// 把带引号的 JSON 字符串原文换成枚举；不是四个枚举之一时返回 false。
bool parseMode(std::string_view raw, ActuatorMode &mode)
{
    if (raw.size() < 2 || raw.front() != '"' || raw.back() != '"') {
        return false;
    }
    const std::string_view text = std::string_view(raw.data() + 1, raw.size() - 2);
    for (const ModeName &item : kModeNames) {
        if (text == item.name) {
            mode = item.mode;
            return true;
        }
    }
    return false;
}

bool parseActuatorAction(std::string_view paras, Command &command)
{
    Object object(paras);
    Member member;
    bool haveMode = false;
    bool haveAlarm = false;
    while (object.next(member)) {
        if (member.key == "mode" && !haveMode) {
            if (!parseMode(member.raw, command.mode)) {
                return false;
            }
            haveMode = true;
        } else if (member.key == "alarm" && !haveAlarm &&
                   (member.type == Type::True || member.type == Type::False)) {
            haveAlarm = true;
            command.alarm = member.type == Type::True;
        } else {
            return false;
        }
    }
    return haveMode && haveAlarm;
}

bool parseEdgePolicy(std::string_view paras, Command &command)
{
    constexpr int kMinSpeedLimit = 20;
    constexpr int kMaxSpeedLimit = 100;
    Object object(paras);
    Member member;
    bool haveHeadlight = false;
    bool haveFan = false;
    bool haveLimit = false;
    while (object.next(member)) {
        if (member.key == "auto_headlight" && !haveHeadlight &&
            (member.type == Type::True || member.type == Type::False)) {
            haveHeadlight = true;
            command.policy.autoHeadlight = member.type == Type::True;
        } else if (member.key == "auto_fan" && !haveFan &&
                   (member.type == Type::True || member.type == Type::False)) {
            haveFan = true;
            command.policy.autoFan = member.type == Type::True;
        } else if (member.key == "speed_limit_pct" && !haveLimit && member.type == Type::Number) {
            int limit = 0;
            if (!json::parseInt(member.raw, limit) || limit < kMinSpeedLimit || limit > kMaxSpeedLimit) {
                return false;
            }
            haveLimit = true;
            command.policy.speedLimitPct = static_cast<uint8_t>(limit);
        } else {
            return false;
        }
    }
    return haveHeadlight && haveFan && haveLimit;
}

bool parseDriveControl(std::string_view paras, Command &command)
{
    return parseDriveRequest(paras, command.drive);
}

struct CommandSpec {
    std::string_view name;
    CommandKind kind;
    bool (*parse)(std::string_view paras, Command &command);
};

constexpr CommandSpec kCommands[] = {
    {"AmbientStrip", CommandKind::AmbientStrip, parseAmbientStrip},
    {"CarEnable", CommandKind::CarEnable, parseCarEnable},
    {"VehicleMotion", CommandKind::VehicleMotion, parseVehicleMotion},
    {"ActuatorAction", CommandKind::ActuatorAction, parseActuatorAction},
    {"EdgePolicy", CommandKind::EdgePolicy, parseEdgePolicy},
    {"BuzzerControl", CommandKind::BuzzerControl, parseBuzzerControl},
    {"DriveControl", CommandKind::DriveControl, parseDriveControl},
};

const CommandSpec *findCommand(std::string_view name)
{
    for (const CommandSpec &spec : kCommands) {
        if (name == spec.name) {
            return &spec;
        }
    }
    return nullptr;
}

}  // 匿名命名空间

std::string_view modeName(ActuatorMode mode)
{
    for (const ModeName &item : kModeNames) {
        if (item.mode == mode) {
            return item.name;
        }
    }
    return "";
}

std::string_view commandName(CommandKind kind)
{
    for (const CommandSpec &spec : kCommands) {
        if (spec.kind == kind) {
            return spec.name;
        }
    }
    return {};
}

bool parseCommand(std::string_view jsonText, Command &command)
{
    // 规则 1：可解析，且顶层是一个对象（允许 JSON 规定的前导空白）。
    size_t start = 0;
    while (start < jsonText.size() && (jsonText[start] == ' ' || jsonText[start] == '\t' ||
                                       jsonText[start] == '\n' || jsonText[start] == '\r')) {
        ++start;
    }
    jsonText.remove_prefix(start);
    if (jsonText.empty() || jsonText.front() != '{' || !json::isValid(jsonText)) {
        return false;
    }
    Object top(jsonText);
    Member member;
    std::string_view service;
    std::string_view name;
    std::string_view paras;
    Type parasType = Type::Null;
    // 顶层恰好三个字段：多出的字段不是未知键就是重复键，都会在下面被拒绝。
    for (; top.next(member);) {
        std::string_view *slot = nullptr;
        if (member.key == "service_id") {
            slot = &service;
        } else if (member.key == "command_name") {
            slot = &name;
        } else if (member.key == "paras") {
            slot = &paras;
            parasType = member.type;
        } else {
            return false;
        }
        if (!slot->empty()) {
            return false;  // 字段重复
        }
        *slot = member.raw;
    }
    // 规则 2：service_id 等于 SmartCockpit，command_name 是支持的命令。
    // 原始文本带引号，所以数字、布尔或转义过的字符串都不会匹配。
    if (service != "\"SmartCockpit\"") {
        return false;
    }
    const CommandSpec *spec = name.size() >= 2 && name.front() == '"' ? findCommand({name.data() + 1, name.size() - 2}) : nullptr;
    if (spec == nullptr) {
        return false;
    }
    // 规则 3：paras 是对象，成员由各命令自己按“不缺也不多”校验。
    if (parasType != Type::Object) {
        return false;
    }
    command.kind = spec->kind;
    return spec->parse(paras, command);
}

size_t formatReceipt(const Command &command, ResultCode code, char *out, size_t capacity)
{
    int length = -1;
    switch (code) {
    case ResultCode::Invalid:
        length = std::snprintf(out, capacity, "{\"result_code\":1}");
        break;
    case ResultCode::Rejected:
        length = std::snprintf(out, capacity, "{\"result_code\":2}");
        break;
    case ResultCode::Executed:
        switch (command.kind) {
        case CommandKind::AmbientStrip:
            length = std::snprintf(out, capacity, "{\"result_code\":0,\"paras\":{\"on\":%s}}",
                                   command.on ? "true" : "false");
            break;
        case CommandKind::CarEnable:
            length = std::snprintf(out, capacity, "{\"result_code\":0,\"paras\":{\"armed\":%s}}",
                                   command.armed ? "true" : "false");
            break;
        case CommandKind::VehicleMotion:
            if (command.durationMs == 0) {
                length = std::snprintf(out, capacity,
                                       "{\"result_code\":0,\"paras\":{\"throttle\":%d,\"steer\":%d}}",
                                       command.throttle, command.steer);
            } else {
                length = std::snprintf(out, capacity,
                                       "{\"result_code\":0,\"paras\":{\"throttle\":%d,\"steer\":%d,\"duration_ms\":%d}}",
                                       command.throttle, command.steer, command.durationMs);
            }
            break;
        case CommandKind::BuzzerControl:
            length = std::snprintf(out, capacity, "{\"result_code\":0,\"paras\":{\"enabled\":%s}}",
                                   command.buzzerEnabled ? "true" : "false");
            break;
        case CommandKind::EdgePolicy:
            length = std::snprintf(out, capacity,
                                   "{\"result_code\":0,\"paras\":{\"auto_headlight\":%s,\"auto_fan\":%s,"
                                   "\"speed_limit_pct\":%d}}",
                                   command.policy.autoHeadlight ? "true" : "false",
                                   command.policy.autoFan ? "true" : "false",
                                   command.policy.speedLimitPct);
            break;
        case CommandKind::ActuatorAction: {
            const std::string_view mode = modeName(command.mode);
            length = std::snprintf(out, capacity, "{\"result_code\":0,\"paras\":{\"mode\":\"%.*s\",\"alarm\":%s}}",
                                   static_cast<int>(mode.size()), mode.data(), command.alarm ? "true" : "false");
            break;
        }
        default:
            break;
        }
        break;
    }
    return length > 0 && static_cast<size_t>(length) < capacity ? static_cast<size_t>(length) : 0;
}

}  // namespace smartmine
