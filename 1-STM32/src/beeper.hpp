#pragma once

// 有源蜂鸣器：PB8，高电平响。核心每轮给出 beeperOn 逻辑值，驱动只负责把电平写到引脚。
class Beeper {
public:
    bool init();
    void setOn(bool on);

private:
    bool ready_ = false;
};
