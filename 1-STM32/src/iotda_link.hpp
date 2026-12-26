#pragma once

class AmbientLight;

namespace Iotda {

void start();
void poll(AmbientLight &lights);
const char *status();

}  // Iotda 命名空间
