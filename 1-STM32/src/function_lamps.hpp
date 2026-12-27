#pragma once

#include <cstdint>

// 五路独立功能灯：PA5 / PC5 / PB1 / PB2 / PF11 对应 LampMask bit0..bit4。
// 全部低电平点亮；未置位的灯保持高电平。
class FunctionLamps {
public:
    bool init();
    void setMask(uint8_t lampMask);

private:
    bool ready_ = false;
    uint8_t mask_ = 0;
};
