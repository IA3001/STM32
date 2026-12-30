#include "core/drive_control.hpp"

#include "core/json.hpp"

#include <cstddef>
#include <limits>

namespace smartmine {
namespace {

constexpr std::string_view kActions[] = {"status", "grant", "arm", "motion", "renew", "revoke", "clear_hold"};
constexpr std::string_view kKeys[] = {
    "action", "boot_epoch", "generation", "seq", "valid_until_ms",
    "lease_id", "owner", "throttle", "steer", "duration_ms",
};

using json::Member;
using json::Type;

std::string_view text(const Member &member)
{
    if (member.type != Type::String || member.raw.size() < 2) {
        return {};
    }
    return member.raw.substr(1, member.raw.size() - 2);
}

bool uint32Value(std::string_view value, uint32_t &out)
{
    if (value.empty() || value.size() > 10) {
        return false;
    }
    out = 0;
    for (char digit : value) {
        if (digit < '0' || digit > '9' ||
            out > (std::numeric_limits<uint32_t>::max() - (digit - '0')) / 10u) {
            return false;
        }
        out = out * 10u + static_cast<unsigned>(digit - '0');
    }
    return true;
}

bool leaseId(std::string_view value)
{
    if (value.size() != 36) {
        return false;
    }
    for (size_t n = 0; n < value.size(); ++n) {
        const char digit = value[n];
        if (n == 8 || n == 13 || n == 18 || n == 23) {
            if (digit != '-') {
                return false;
            }
        } else if ((digit < '0' || digit > '9') && (digit < 'a' || digit > 'f')) {
            return false;
        }
    }
    return true;
}

bool percent(const Member &member, int &value)
{
    return member.type == Type::Number && json::parseInt(member.raw, value) && value >= -100 && value <= 100;
}

bool parseAction(std::string_view value, DriveAction &action)
{
    for (unsigned n = 0; n < sizeof(kActions) / sizeof(*kActions); ++n) {
        if (kActions[n] == value) {
            action = static_cast<DriveAction>(n);
            return true;
        }
    }
    return false;
}

}  // namespace

std::string_view driveActionName(DriveAction action)
{
    return kActions[static_cast<unsigned>(action)];
}

const char *driveOwnerName(DriveOwner owner)
{
    switch (owner) {
    case DriveOwner::Local: return "local";
    case DriveOwner::Dispatcher: return "dispatcher";
    case DriveOwner::None: return "none";
    }
    return "none";
}

bool parseDriveRequest(std::string_view paras, DriveRequest &request)
{
    json::Object object(paras);
    Member member;
    unsigned fields = 0;
    while (object.next(member)) {
        unsigned index = 0;
        while (index < sizeof(kKeys) / sizeof(*kKeys) && kKeys[index] != member.key) {
            ++index;
        }
        const unsigned mask = 1u << index;
        if (fields & mask) {
            return false;
        }
        fields |= mask;

        const auto value = text(member);
        switch (index) {
        case 0:
            if (!parseAction(value, request.action)) return false;
            break;
        case 1:
            if (!uint32Value(value, request.epoch) || !request.epoch) return false;
            break;
        case 2:
            if (member.type != Type::Number || !uint32Value(member.raw, request.generation)) return false;
            break;
        case 3:
            if (member.type != Type::Number || !uint32Value(member.raw, request.seq) || !request.seq) return false;
            break;
        case 4:
            if (member.type != Type::Number || !uint32Value(member.raw, request.validUntilMs)) return false;
            break;
        case 5:
            if (!leaseId(value)) return false;
            request.lease = value;
            break;
        case 6:
            if (value == "local") request.owner = DriveOwner::Local;
            else if (value == "dispatcher") request.owner = DriveOwner::Dispatcher;
            else return false;
            break;
        case 7: if (!percent(member, request.throttle)) return false; break;
        case 8: if (!percent(member, request.steer)) return false; break;
        case 9:
            if (member.type != Type::Number || !json::parseInt(member.raw, request.durationMs) ||
                request.durationMs < 100 || request.durationMs > 500) return false;
            break;
        default:
            return false;
        }
    }

    constexpr unsigned kCommon = 0x1f;
    constexpr unsigned kLease = kCommon | (1u << 5);
    switch (request.action) {
    case DriveAction::Status: return fields == 1;
    case DriveAction::Grant: return fields == (kLease | (1u << 6));
    case DriveAction::Move: {
        // Omitting duration selects the stateful mode. The requested speed
        // stays latched until the next motion command or an explicit stop.
        constexpr unsigned kMove = kLease | (3u << 7);
        constexpr unsigned kMoveTimed = kMove | (1u << 9);
        return fields == kMove || fields == kMoveTimed;
    }
    case DriveAction::Arm:
    case DriveAction::Renew: return fields == kLease;
    case DriveAction::Revoke:
    case DriveAction::ClearHold: return fields == kCommon;
    }
    return false;
}

}  // namespace smartmine
