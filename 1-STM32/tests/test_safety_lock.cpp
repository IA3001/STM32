#include "fake_port.hpp"

// 安全锁、运动看门狗与 SafetyHold。只经硬件端口接缝观察。

using namespace smartmine;
using smartmine::test::FakePort;

namespace {

// 构造并下发一条 VehicleMotion 命令。
CommandOutcome motion(TruckCore &core, int throttle, int steer, int durationMs, uint32_t nowMs)
{
    char json[160];
    std::snprintf(json, sizeof(json),
                  "{\"service_id\":\"SmartCockpit\",\"command_name\":\"VehicleMotion\","
                  "\"paras\":{\"throttle\":%d,\"steer\":%d,\"duration_ms\":%d}}",
                  throttle, steer, durationMs);
    return core.onCommand("motion", json, nowMs);
}

CommandOutcome enable(TruckCore &core, bool armed, uint32_t nowMs)
{
    return core.onCommand("enable",
                          armed ? R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})"
                                : R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":false}})",
                          nowMs);
}

// 构造一条 ActuatorAction 命令载荷。
std::string actuator(std::string_view mode, bool alarm)
{
    char json[120];
    std::snprintf(json, sizeof(json),
                  "{\"service_id\":\"SmartCockpit\",\"command_name\":\"ActuatorAction\","
                  "\"paras\":{\"mode\":\"%.*s\",\"alarm\":%s}}",
                  static_cast<int>(mode.size()), mode.data(), alarm ? "true" : "false");
    return json;
}

}  // 匿名命名空间

TEST(failed_motor_initialization_keeps_mqtt_can_lamps_and_telemetry_locked)
{
    FakePort port(false);
    TruckCore core(port);
    core.init(0);
    core.setCloudSubscribed(true, 1);

    CHECK_EQ(enable(core, true, 10).code, ResultCode::Rejected);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":2})");
    CHECK_EQ(motion(core, 40, 0, 500, 20).code, ResultCode::Rejected);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":2})");
    CHECK(!core.onCanFrame(test::canFrame(0x1ABCDE02, "013C0005"), 30));
    core.reportCanHeartbeat("normal", 0, 0);
    CHECK(port.lastLine().find("motor_cmds=0") != std::string::npos);
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK_EQ(port.outputs().rightWheel, WheelOutput{});
    CHECK_EQ(port.outputs().lampMask, 18);
    core.reportProperties(31);
    CHECK(port.lastReport().find(R"("MotorArmed":false,"SpeedPct":0)") != std::string::npos);
    CHECK(port.lastReport().find(R"("SafetyHold":false,"LampMask":18)") != std::string::npos);

    CHECK_EQ(enable(core, false, 40).code, ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"armed":false}})");
    CHECK(core.onCanFrame(test::canFrame(0x1ABCDE02, "003C0005"), 50));
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK_EQ(port.outputs().rightWheel, WheelOutput{});
    CHECK_EQ(port.outputs().lampMask, 18);
}

TEST(watchdog_zeroes_the_wheels_when_the_accepted_duration_elapses_and_keeps_drive_armed)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    motion(core, 40, 0, 300, 10);

    core.tick(309);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 40}));

    core.tick(310);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().lampMask, 0);  // 看门狗到期不改变 MotorArmed，锁定灯保持熄灭
}

TEST(watchdog_caps_the_effective_duration_at_500_ms)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    motion(core, 40, 0, 2000, 10);

    core.tick(509);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 40}));

    core.tick(510);  // 10 + min(2000, 500)
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
}

TEST(a_new_motion_command_restarts_the_watchdog)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    motion(core, 40, 0, 500, 0);
    CHECK_EQ(port.outputs().wheelDeadlineMs, 500u);
    motion(core, 40, 0, 500, 400);
    CHECK_EQ(port.outputs().wheelDeadlineMs, 900u);

    core.tick(899);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 40}));

    core.tick(900);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
}

TEST(a_shorter_motion_command_shortens_the_watchdog_instead_of_extending_it)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    motion(core, 40, 0, 500, 0);
    motion(core, 40, 0, 100, 400);  // 看门狗重置为 400 + 100

    core.tick(499);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 40}));

    core.tick(500);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
}

TEST(car_enable_false_stops_the_wheels_at_once_and_lights_the_lock_lamp)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    motion(core, 40, 0, 500, 10);

    const CommandOutcome outcome = enable(core, false, 100);

    CHECK_EQ(outcome.code, ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"armed":false}})");
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().lampMask, 2);
}

TEST(rearming_after_a_stop_does_not_resume_the_old_motion)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    motion(core, 40, 0, 500, 10);
    enable(core, false, 100);

    enable(core, true, 200);

    // 原指令的看门狗（510）还没到期，但锁死时它已被清除，要等新的 VehicleMotion。
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().lampMask, 0);
}

TEST(actuator_action_alarm_engages_safety_hold_and_cuts_the_drive)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    motion(core, 40, 0, 500, 10);

    const CommandOutcome outcome = core.onCommand(
        "req-4",
        R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":false}})",
        20);

    CHECK_EQ(outcome.code, ResultCode::Executed);
    CHECK_EQ(outcome.commandName, "ActuatorAction");
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"mode":"ALARM","alarm":false}})");
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().lampMask, 2);  // 动力已锁定：锁定灯亮，装卸灯灭
}

TEST(while_safety_hold_is_engaged_arming_and_motion_are_refused_with_result_code_2)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onCommand(
        "req-4",
        R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":false}})",
        0);

    const CommandOutcome arming = enable(core, true, 10);
    CHECK_EQ(arming.code, ResultCode::Rejected);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":2})");

    const CommandOutcome driving = motion(core, 40, 0, 300, 20);
    CHECK_EQ(driving.code, ResultCode::Rejected);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":2})");
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Coast, 0}));
    CHECK_EQ(port.outputs().lampMask, 2);
}

TEST(leaving_alarm_clears_safety_hold_but_the_drive_stays_locked_until_rearmed)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onCommand(
        "req-4",
        R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":false}})",
        0);
    core.onCommand(
        "req-5",
        R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"IDLE","alarm":false}})",
        10);

    // 联锁已解除，但动力仍保持锁定：锁定灯还亮着。
    CHECK_EQ(port.outputs().lampMask, 2);

    // 解除联锁后可以重新解锁并行驶。
    CHECK_EQ(enable(core, true, 20).code, ResultCode::Executed);
    CHECK_EQ(motion(core, 40, 0, 300, 30).code, ResultCode::Executed);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 40}));
}

TEST(load_and_dump_light_the_loading_lamp_and_idle_turns_it_off)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    core.onCommand("req-6", actuator("LOAD", false), 10);
    CHECK_EQ(port.outputs().lampMask, 6);  // 锁定灯 2 + 装卸灯 4

    core.onCommand("req-7", actuator("DUMP", false), 20);
    CHECK_EQ(port.outputs().lampMask, 6);

    core.onCommand("req-8", actuator("IDLE", false), 30);
    CHECK_EQ(port.outputs().lampMask, 2);
}

TEST(alarm_true_pulses_the_beeper_200_ms_on_and_300_ms_off)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    CHECK_EQ(port.outputs().beeperOn, false);

    core.onCommand("req-9", actuator("LOAD", true), 1000);
    CHECK_EQ(port.outputs().beeperOn, true);

    core.tick(1199);
    CHECK_EQ(port.outputs().beeperOn, true);
    core.tick(1200);
    CHECK_EQ(port.outputs().beeperOn, false);
    core.tick(1499);
    CHECK_EQ(port.outputs().beeperOn, false);
    core.tick(1500);
    CHECK_EQ(port.outputs().beeperOn, true);
    core.tick(1699);
    CHECK_EQ(port.outputs().beeperOn, true);
    core.tick(1700);
    CHECK_EQ(port.outputs().beeperOn, false);

    core.onCommand("req-10", actuator("LOAD", false), 1800);
    CHECK_EQ(port.outputs().beeperOn, false);
}

TEST(repeating_the_same_alarm_command_does_not_restart_the_pulse_phase)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onCommand("req-11", actuator("DUMP", true), 0);

    core.onCommand("req-12", actuator("DUMP", true), 250);  // 幂等：此刻应处于停的部分

    CHECK_EQ(port.outputs().beeperOn, false);
}

TEST(ambient_strip_on_false_turns_the_ambient_lights_off_and_echoes_the_receipt)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    CHECK_EQ(port.outputs().ambient, AmbientMode::Flow);

    const CommandOutcome outcome = core.onCommand(
        "req-13", R"({"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":false}})", 10);

    CHECK_EQ(outcome.code, ResultCode::Executed);
    CHECK_EQ(outcome.commandName, "AmbientStrip");
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"on":false}})");
    CHECK_EQ(port.outputs().ambient, AmbientMode::Off);
}

TEST(alarm_with_alarm_true_holds_all_ambient_lights_on_and_then_resumes_the_flow)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    core.onCommand("req-14", actuator("ALARM", true), 10);
    CHECK_EQ(port.outputs().ambient, AmbientMode::HoldAllOn);

    core.onCommand("req-15", actuator("IDLE", false), 20);
    CHECK_EQ(port.outputs().ambient, AmbientMode::Flow);
}

TEST(after_a_hold_the_ambient_lights_return_to_off_if_they_were_switched_off_before)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onCommand("req-16", R"({"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":false}})", 0);

    core.onCommand("req-17", actuator("ALARM", true), 10);
    CHECK_EQ(port.outputs().ambient, AmbientMode::HoldAllOn);

    core.onCommand("req-18", actuator("DUMP", false), 20);
    CHECK_EQ(port.outputs().ambient, AmbientMode::Off);
}

TEST(the_beeper_flag_alone_does_not_touch_the_ambient_lights)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    core.onCommand("req-19", actuator("LOAD", true), 10);

    CHECK_EQ(port.outputs().beeperOn, true);
    CHECK_EQ(port.outputs().ambient, AmbientMode::Flow);
}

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
