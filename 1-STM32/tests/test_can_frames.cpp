#include "fake_port.hpp"

using namespace smartmine;
using smartmine::test::canFrame;
using smartmine::test::FakePort;

TEST(ambient_can_and_mqtt_share_the_same_switch_and_duplicate_frames_do_not_restart_flow)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    CHECK(core.onCanFrame(canFrame(0x1ABCDE01, "00"), 1));
    CHECK_EQ(port.outputs().ambient, AmbientMode::Off);
    core.onCommand("light", R"({"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":true}})", 2);
    CHECK_EQ(port.outputs().ambient, AmbientMode::Flow);
    const int writes = port.applyCount();
    CHECK(core.onCanFrame(canFrame(0x1ABCDE01, "01"), 3));
    CHECK_EQ(port.applyCount(), writes);
    CHECK_EQ(port.receipts().size(), 1u);  // CAN 不发送 MQTT 回执
    const auto encoded = encodeCan(AmbientCan{true});
    CHECK_EQ(encoded.id, 0x1ABCDE01u);
    CHECK(encoded.extended && !encoded.remote);
    CHECK_EQ(encoded.size, 1);
    CHECK_EQ(encoded.data[0], 1);
    CHECK_EQ(encodeCan(AmbientCan{false}).data[0], 0);
}

TEST(motor_can_decodes_signed_bytes_and_uses_the_same_watchdog_and_lock_as_mqtt)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    const CanFrame reverse = canFrame(0x1ABCDE02, "01C4CE03");
    const auto encoded = encodeCan(MotorCan{MotorCanAction::UnlockAndMove, -60, -50, 3});
    CHECK(encoded.has_value());
    CHECK_EQ(encoded->id, reverse.id);
    CHECK(encoded->extended && !encoded->remote);
    CHECK_EQ(encoded->size, reverse.size);
    CHECK(std::string_view(reinterpret_cast<const char *>(encoded->data), encoded->size) ==
          std::string_view(reinterpret_cast<const char *>(reverse.data), reverse.size));
    CHECK(!encodeCan(MotorCan{MotorCanAction::UnlockAndMove, -101, 0, 1}));

    CHECK(core.onCanFrame(reverse, 10));
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Reverse, 100}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Reverse, 10}));
    core.tick(309);
    CHECK_EQ(port.outputs().rightWheel.powerPct, 10);
    core.tick(310);
    CHECK_EQ(port.outputs().rightWheel, WheelOutput{});
    CHECK_EQ(port.outputs().lampMask, 0);

    CHECK(core.onCanFrame(canFrame(0x1ABCDE02, "013C0014"), 400));
    core.tick(899);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 60);
    core.tick(900);
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK(core.onCanFrame(reverse, 901));
    CHECK(core.onCanFrame(canFrame(0x1ABCDE02, "003C0001"), 902));
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK_EQ(port.outputs().lampMask, 2);
}

TEST(actuator_can_limits_speed_without_reenabling_automatic_policies_and_latches_safety)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onCommand("p", R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":false,"auto_fan":false,"speed_limit_pct":100}})", 1);
    core.onLightSample(10, 2);
    core.onClimateSample({true, 450, 56}, 3);
    CHECK(core.onCanFrame(canFrame(0x1ABCDE02, "013C0005"), 4));
    CHECK(core.onCanFrame(canFrame(0x1ABCDE03, "010028"), 5));
    CHECK_EQ(port.outputs().lampMask, 4);
    CHECK_EQ(port.outputs().fan.powerPct, 0);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 40);

    const auto encoded = encodeCan(ActuatorCan{ActuatorMode::Alarm, true, 40});
    CHECK(encoded.has_value());
    CHECK_EQ(encoded->id, 0x1ABCDE03u);
    CHECK(encoded->extended && !encoded->remote);
    CHECK_EQ(encoded->size, 3);
    CHECK_EQ(encoded->data[0], 3);
    CHECK_EQ(encoded->data[1], 1);
    CHECK_EQ(encoded->data[2], 0x28);
    CHECK(!encodeCan(ActuatorCan{ActuatorMode::Load, false, 19}));
    CHECK(core.onCanFrame(canFrame(0x1ABCDE03, "030128"), 6));
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK_EQ(port.outputs().lampMask, 2);
    CHECK(port.outputs().beeperOn);
    CHECK_EQ(port.outputs().ambient, AmbientMode::HoldAllOn);
    CHECK(!core.onCanFrame(canFrame(0x1ABCDE02, "013C0005"), 7));
    CHECK(!core.onCanFrame(canFrame(0x1ABCDE02, "023C0003"), 7));
    CHECK(!core.onCanFrame(canFrame(0x1ABCDE02, "00000001"), 8));
    CHECK(core.onCanFrame(canFrame(0x1ABCDE03, "020028"), 9));
    CHECK_EQ(port.outputs().lampMask, 6);
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK(core.onCanFrame(canFrame(0x1ABCDE02, "013C0005"), 10));
    CHECK_EQ(port.outputs().leftWheel.powerPct, 40);
}

TEST(can_motion_and_parking_cannot_unlock_during_a_hold)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    const auto move = canFrame(kMotorCanId, "02280003");
    const auto park = canFrame(kMotorCanId, "02000001");
    const auto unlock = canFrame(kMotorCanId, "01000001");
    const auto lock = canFrame(kMotorCanId, "00000001");

    CHECK(!core.onCanFrame(move, 1));
    CHECK(!core.onCanFrame(park, 2));
    CHECK(core.onCanFrame(unlock, 3));
    CHECK(core.onCanFrame(move, 4));
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 40}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Forward, 40}));
    CHECK(core.onCanFrame(park, 5));
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK(core.onCanFrame(move, 6));  // Normal parking preserves an unlocked state.

    CHECK(core.onCanFrame(lock, 7));
    CHECK(!core.onCanFrame(move, 8));  // Late renewal.
    CHECK(!core.onCanFrame(park, 9));  // Then the client releases the button.
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK_EQ(port.outputs().rightWheel, WheelOutput{});
    core.reportCanHeartbeat();
    CHECK(port.lastLine().find("can_rx=9 ambient_cmds=0 motor_cmds=5") != std::string::npos);
    CHECK(port.lastLine().find("last_frame=1ABCDE02#00000001 motor_armed=0") != std::string::npos);
    CHECK(core.onCanFrame(unlock, 10));
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
}

TEST(invalid_frames_are_atomic_and_do_not_refresh_the_motion_watchdog)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    CHECK(core.onCanFrame(canFrame(0x1ABCDE02, "013C0005"), 10));
    CanFrame standard = canFrame(0x1ABCDE02, "00000001");
    standard.extended = false;
    CanFrame remote = canFrame(0x1ABCDE02, "00000001");
    remote.remote = true;
    const CanFrame invalid[] = {
        standard, remote, canFrame(0x1ABCDE05, "00"),
        canFrame(kBuzzerCanId, ""), canFrame(kBuzzerCanId, "0000"), canFrame(kBuzzerCanId, "02"),
        canFrame(0x1ABCDE01, ""), canFrame(0x1ABCDE01, "0000"), canFrame(0x1ABCDE01, "02"),
        canFrame(0x1ABCDE02, "013C00"), canFrame(0x1ABCDE02, "013C000500"),
        canFrame(0x1ABCDE02, "033C0005"), canFrame(0x1ABCDE02, "01960005"),
        canFrame(0x1ABCDE02, "013C6505"), canFrame(0x1ABCDE02, "013C0000"),
        canFrame(0x1ABCDE02, "013C0015"), canFrame(0x1ABCDE02, "00650001"),
        canFrame(0x1ABCDE03, "0301"), canFrame(0x1ABCDE03, "03012800"),
        canFrame(0x1ABCDE03, "040064"), canFrame(0x1ABCDE03, "030228"),
        canFrame(0x1ABCDE03, "030113"), canFrame(0x1ABCDE03, "030165"),
    };
    const ActuatorOutputs before = port.outputs();
    for (const auto &frame : invalid) {
        CHECK(!core.onCanFrame(frame, 509));
        CHECK_EQ(port.outputs(), before);
    }
    core.tick(510);
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK_EQ(port.outputs().lampMask, 0);
}

TEST(can_readback_preserves_the_old_ambient_line_and_counts_only_executed_frames)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.reportCanHeartbeat();
    CHECK_EQ(port.lastLine(),
             "heartbeat can_rx=0 ambient_cmds=0 last_ambient=none\r\n"
             "heartbeat can_rx=0 ambient_cmds=0 motor_cmds=0 actuator_cmds=0 alarm=0 last_frame=none "
             "motor_armed=0 safety_hold=0 left=0 right=0 beeper=0 mode=IDLE motion_only=1 "
             "buzzer_cmds=0 buzzer_enabled=0 buzzer_active=0 buzzer_alarm_active=0\r\n"
             "heartbeat can_rx=0 ambient_cmds=0 motor_cmds=0 actuator_cmds=0 alarm=0 last_frame=none "
             "motor_armed=0 safety_hold=0 left=0 right=0 beeper=0 mode=IDLE motion_only=1\r\n");
    CHECK(core.onCanFrame(canFrame(0x1ABCDE01, "00"), 1));
    CHECK(!core.onCanFrame(canFrame(0x1ABCDE01, "02"), 2));
    CHECK(core.onCanFrame(canFrame(0x1ABCDE02, "01C4CE03"), 3));
    CHECK(core.onCanFrame(canFrame(0x1ABCDE03, "030128"), 4));
    CHECK(!core.onCanFrame(canFrame(0x1ABCDE02, "00000001"), 5));
    core.reportCanHeartbeat();
    CHECK_EQ(port.lastLine(),
             "heartbeat can_rx=5 ambient_cmds=1 last_ambient=1ABCDE01#00\r\n"
             "heartbeat can_rx=5 ambient_cmds=1 motor_cmds=1 actuator_cmds=1 alarm=1 last_frame=1ABCDE03#030128 "
             "motor_armed=0 safety_hold=1 left=0 right=0 beeper=1 mode=ALARM motion_only=1 "
             "buzzer_cmds=0 buzzer_enabled=0 buzzer_active=1 buzzer_alarm_active=1\r\n"
             "heartbeat can_rx=5 ambient_cmds=1 motor_cmds=1 actuator_cmds=1 alarm=1 last_frame=1ABCDE03#030128 "
             "motor_armed=0 safety_hold=1 left=0 right=0 beeper=1 mode=ALARM motion_only=1\r\n");
}

TEST(can_readback_preserves_all_lines_as_counters_grow)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    const auto ambient = canFrame(0x1ABCDE01, "00");
    const auto actuator = canFrame(0x1ABCDE03, "010064");
    const auto reverse = canFrame(0x1ABCDE02, "019C0005");
    for (int count = 0; count < 1000; ++count) {
        CHECK(core.onCanFrame(ambient, 1));
        CHECK(core.onCanFrame(actuator, 1));
        CHECK(core.onCanFrame(reverse, 1));
    }
    core.reportCanHeartbeat();
    CHECK_EQ(port.lastLine(),
             "heartbeat can_rx=3000 ambient_cmds=1000 last_ambient=1ABCDE01#00\r\n"
             "heartbeat can_rx=3000 ambient_cmds=1000 motor_cmds=1000 actuator_cmds=1000 alarm=0 "
             "last_frame=1ABCDE02#019C0005 motor_armed=1 safety_hold=0 left=-100 right=-100 beeper=0 mode=LOAD motion_only=1 "
             "buzzer_cmds=0 buzzer_enabled=0 buzzer_active=0 buzzer_alarm_active=0\r\n"
             "heartbeat can_rx=3000 ambient_cmds=1000 motor_cmds=1000 actuator_cmds=1000 alarm=0 "
             "last_frame=1ABCDE02#019C0005 motor_armed=1 safety_hold=0 left=-100 right=-100 beeper=0 mode=LOAD motion_only=1\r\n");
}

TEST(buzzer_can_only_controls_the_manual_request_and_reports_the_effective_state)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    CHECK(core.onCanFrame(canFrame(kMotorCanId, "013C0005"), 1));
    CHECK(core.onCanFrame(canFrame(kActuatorCanId, "010028"), 2));
    CHECK(core.onCanFrame(canFrame(kBuzzerCanId, "01"), 3));
    CHECK(port.outputs().beeperOn);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 40);
    CHECK_EQ(port.outputs().lampMask, static_cast<uint8_t>(Lamp::Load));
    core.tick(203);
    CHECK(!port.outputs().beeperOn);
    CHECK(core.onCanFrame(canFrame(kBuzzerCanId, "01"), 210));
    CHECK(!port.outputs().beeperOn);
    core.reportCanHeartbeat();
    CHECK(port.lastLine().find("last_frame=1ABCDE04#01 motor_armed=1 safety_hold=0") != std::string::npos);
    CHECK(port.lastLine().find("buzzer_cmds=2 buzzer_enabled=1 buzzer_active=1 buzzer_alarm_active=0") != std::string::npos);

    CHECK(core.onCanFrame(canFrame(kActuatorCanId, "030128"), 211));
    CHECK(port.outputs().beeperOn);
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK(core.onCanFrame(canFrame(kBuzzerCanId, "00"), 212));
    CHECK(port.outputs().beeperOn);
    CHECK_EQ(port.outputs().ambient, AmbientMode::HoldAllOn);
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    core.reportCanHeartbeat();
    CHECK(port.lastLine().find("last_frame=1ABCDE04#00 motor_armed=0 safety_hold=1") != std::string::npos);
    CHECK(port.lastLine().find("buzzer_cmds=3 buzzer_enabled=0 buzzer_active=1 buzzer_alarm_active=1") != std::string::npos);
    CHECK(core.onCanFrame(canFrame(kActuatorCanId, "020028"), 213));
    CHECK(!port.outputs().beeperOn);
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    CHECK_EQ(port.outputs().lampMask, static_cast<uint8_t>(Lamp::Lock) | static_cast<uint8_t>(Lamp::Load));
}
