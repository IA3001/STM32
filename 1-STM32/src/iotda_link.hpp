#pragma once

#include <string_view>

namespace smartmine { class TruckCore; }

namespace Iotda {

void start();
void poll(smartmine::TruckCore &core);
void publishCommandResult(std::string_view requestId, std::string_view json);
void publishProperties(std::string_view json);
const char *status();

}  // Iotda 命名空间
