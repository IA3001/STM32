#pragma once

#include <string_view>

namespace Iotda {

bool parseAmbientCommand(std::string_view json, bool &enabled);

}  // Iotda 命名空间
