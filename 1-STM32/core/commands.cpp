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

struct CommandSpec {
    std::string_view name;
    CommandKind kind;
    bool (*parse)(std::string_view paras, Command &command);
};

constexpr CommandSpec kCommands[] = {
    {"CarEnable", CommandKind::CarEnable, parseCarEnable},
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
        default:
            break;
        }
        break;
    }
    return length > 0 && static_cast<size_t>(length) < capacity ? static_cast<size_t>(length) : 0;
}

}  // namespace smartmine
