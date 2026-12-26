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

TEST(car_enable_true_unlocks_drive_and_turns_off_the_lock_lamp)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    const CommandOutcome outcome = core.onCommand(
        "req-1", R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})", 10);

    CHECK_EQ(outcome.code, ResultCode::Executed);
    CHECK_EQ(outcome.commandName, "CarEnable");
    CHECK_EQ(port.receipts().size(), 1u);
    CHECK_EQ(port.receipts()[0].first, "req-1");
    CHECK_EQ(port.receipts()[0].second, R"({"result_code":0,"paras":{"armed":true}})");
    CHECK_EQ(port.outputs().lampMask, 0);
}

TEST(vehicle_motion_is_refused_with_result_code_2_while_drive_is_locked)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    const CommandOutcome outcome = core.onCommand(
        "req-2",
        R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":300}})",
        10);

    CHECK_EQ(outcome.code, ResultCode::Rejected);
    CHECK_EQ(outcome.commandName, "VehicleMotion");
    CHECK_EQ(port.lastReceipt(), R"({"result_code":2})");
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Coast, 0}));
}

TEST(vehicle_motion_drives_both_wheels_by_differential_mixing_and_echoes_its_parameters)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onCommand("req-a", R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})", 5);

    const CommandOutcome outcome = core.onCommand(
        "req-3",
        R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":-20,"duration_ms":300}})",
        10);

    CHECK_EQ(outcome.code, ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"throttle":40,"steer":-20,"duration_ms":300}})");
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 20}));   // 左 = 油门 + 转向
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Forward, 60}));  // 右 = 油门 − 转向
}
