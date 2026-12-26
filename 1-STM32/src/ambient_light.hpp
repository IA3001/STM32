#pragma once

#include "core/hardware_port.hpp"

class AmbientLight {
public:
    void init(uint32_t now);
    void setMode(smartmine::AmbientMode mode, uint32_t now);
    void tick(uint32_t now);

private:
    uint32_t lastStepAt_ = 0;
    unsigned step_ = 0;
    uint32_t pausedAt_ = 0;
    bool flowBeforePause_ = false;
    smartmine::AmbientMode mode_ = smartmine::AmbientMode::Off;
};
