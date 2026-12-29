#pragma once

#include <cstdint>
#include <string_view>

namespace smartmine {

constexpr uint32_t kDriveWindowMs = 1500;
constexpr uint32_t kParkedDriveLeaseMs = 5000;

enum class DriveAction : uint8_t { Status, Grant, Arm, Move, Renew, Revoke, ClearHold };
enum class DriveOwner : uint8_t { None, Local, Dispatcher };

struct DriveRequest {
    DriveAction action = DriveAction::Status;
    DriveOwner owner = DriveOwner::None;
    std::string_view lease;
    uint32_t epoch = 0;
    uint32_t generation = 0;
    uint32_t seq = 0;
    uint32_t validUntilMs = 0;
    int throttle = 0;
    int steer = 0;
    int durationMs = 0;
};

bool parseDriveRequest(std::string_view paras, DriveRequest &request);
std::string_view driveActionName(DriveAction action);
const char *driveOwnerName(DriveOwner owner);

}  // namespace smartmine
