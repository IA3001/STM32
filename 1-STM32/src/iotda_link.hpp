#pragma once

#include <cstdint>
#include <string_view>

namespace smartmine { class TruckCore; }

namespace Iotda {

void start(uint32_t now);
void poll(smartmine::TruckCore &core, uint32_t now);
void publishCommandResult(std::string_view requestId, std::string_view json);
void publishProperties(std::string_view json);
const char *status();

}  // Iotda 命名空间
