#include "fake_port.hpp"

// 安全锁、运动看门狗与 SafetyHold。只经硬件端口接缝观察。

using namespace smartmine;
using smartmine::test::FakePort;

TEST(boot_keeps_drive_locked_with_zero_outputs)
{
    FakePort port;
    TruckCore core(port);

    core.init(0);

    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().lampMask, 2);  // 只点亮锁定灯
    CHECK_EQ(port.outputs().ambient, AmbientMode::Flow);
}
