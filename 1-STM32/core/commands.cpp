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

struct IntParam {
    std::string_view key;
    int min;
    int max;
    int Command::*field;
};

// paras 里恰好是给定的几个 int 参数，不缺、不多，各自在取值范围内。
bool parseIntParas(std::string_view paras, const IntParam *params, size_t count, Command &command)
{
    Object object(paras);
    Member member;
    unsigned found = 0;
    while (object.next(member)) {
        size_t index = count;
        for (size_t n = 0; n < count; ++n) {
            if (member.key == params[n].key && (found & (1u << n)) == 0) {
                index = n;
                break;
            }
        }
        int value = 0;
        if (index == count || member.type != Type::Number || !json::parseInt(member.raw, value) ||
            value < params[index].min || value > params[index].max) {
            return false;
        }
        found |= 1u << index;
        command.*(params[index].field) = value;
    }
    return found == (1u << count) - 1;
}

constexpr IntParam kMotionParams[] = {
    {"throttle", -100, 100, &Command::throttle},
    {"steer", -100, 100, &Command::steer},
    {"duration_ms", 100, 2000, &Command::durationMs},
};

bool parseVehicleMotion(std::string_view paras, Command &command)
{
    return parseIntParas(paras, kMotionParams, 3, command);
}

struct CommandSpec {
    std::string_view name;
    CommandKind kind;
    bool (*parse)(std::string_view paras, Command &command);
};

constexpr CommandSpec kCommands[] = {
    {"CarEnable", CommandKind::CarEnable, parseCarEnable},
    {"VehicleMotion", CommandKind::VehicleMotion, parseVehicleMotion},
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
    // 规则 1：可解析，且顶层是一个对象。
    if (jsonText.empty() || jsonText.front() != '{' || !json::isValid(jsonText)) {
        return false;
    }
    Object top(jsonText);
    Member member;
    std::string_view service;
    std::string_view name;
    std::string_view paras;
    Type parasType = Type::Null;
    for (int count = 0; top.next(member); ++count) {
        if (count >= 3) {
            return false;  // 顶层恰好三个字段
        }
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
    // 规则 2：service_id 等于 SmartCockpit，command_name 是五条命令之一。
    // 原始文本带引号，所以数字、布尔或转义过的字符串都不会匹配。
    if (service != "\"SmartCockpit\"") {
        return false;
    }
    const CommandSpec *spec = name.size() >= 2 && name.front() == '"' ? findCommand(name.substr(1, name.size() - 2)) : nullptr;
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
        case CommandKind::CarEnable:
            length = std::snprintf(out, capacity, "{\"result_code\":0,\"paras\":{\"armed\":%s}}",
                                   command.armed ? "true" : "false");
            break;
        case CommandKind::VehicleMotion:
            length = std::snprintf(out, capacity,
                                   "{\"result_code\":0,\"paras\":{\"throttle\":%d,\"steer\":%d,\"duration_ms\":%d}}",
                                   command.throttle, command.steer, command.durationMs);
            break;
        default:
            break;
        }
        break;
    }
    return length > 0 && static_cast<size_t>(length) < capacity ? static_cast<size_t>(length) : 0;
}

}  // namespace smartmine
