#include "core/can_protocol.hpp"

namespace smartmine {
namespace {

bool matches(const CanFrame &frame, uint32_t id, uint8_t size)
{
    return frame.extended && !frame.remote && frame.id == id && frame.size == size;
}

}  // 匿名命名空间

CanFrame encodeCan(AmbientCan command)
{
    return {kAmbientCanId, true, false, 1, {static_cast<uint8_t>(command.on)}};
}

std::optional<AmbientCan> decodeAmbientCan(const CanFrame &frame)
{
    if (!matches(frame, kAmbientCanId, 1) || frame.data[0] > 1) {
        return std::nullopt;
    }
    return AmbientCan{frame.data[0] == 1};
}

}  // namespace smartmine
