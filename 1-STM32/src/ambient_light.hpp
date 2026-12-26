#pragma once

#include <cstdint>

class AmbientLight {
public:
    void init(uint32_t now);
    void setEnabled(bool enabled, uint32_t now);
    void tick(uint32_t now);

private:
    uint32_t lastStepAt_ = 0;
    unsigned step_ = 0;
    bool enabled_ = false;
};
