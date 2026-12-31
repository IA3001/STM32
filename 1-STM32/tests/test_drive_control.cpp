#include "fake_port.hpp"

using namespace smartmine;
using smartmine::test::FakePort;

namespace {
constexpr auto kLease = "\"lease_id\":\"bbed0681-4d7c-495f-ad0f-78f57fe50ba6\"";
constexpr auto kLegacyArm = R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})";
constexpr auto kLegacyStop = R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":false}})";
constexpr auto kAlarm = R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":false}})";
constexpr auto kTestAlarm = R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"IDLE","alarm":true}})";
constexpr auto kSafetyAlarm = R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true}})";
constexpr auto kIdle = R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"IDLE","alarm":false}})";

ResultCode send(TruckCore &core, uint32_t now, uint32_t seq, uint32_t generation, std::string_view action,
                std::string extra = {}, uint32_t epoch = 42, uint32_t validity = 1000,
                std::string_view requestId = "drive-1")
{
    const std::string json = "{\"service_id\":\"SmartCockpit\",\"command_name\":\"DriveControl\",\"paras\":{\"action\":\"" +
        std::string(action) + "\",\"boot_epoch\":\"" + std::to_string(epoch) + "\",\"generation\":" + std::to_string(generation) +
        ",\"seq\":" + std::to_string(seq) + ",\"valid_until_ms\":" + std::to_string(now + validity) +
        (extra.empty() ? "" : "," + extra) + "}}";
    return core.onCommand(requestId, json, now).code;
}

std::string grant(std::string_view owner)
{
    return std::string(kLease) + ",\"owner\":\"" + std::string(owner) + "\"";
}

std::string move(int value)
{
    return std::string(kLease) + ",\"throttle\":" + std::to_string(value) + ",\"steer\":0,\"duration_ms\":500";
}

TEST(drive_status_and_renew_are_silent_maintenance_commands)
{
    FakePort port;
    TruckCore core(port);
    core.init(0, true, 42);
    core.setCloudSubscribed(true, 0);

    CHECK_EQ(send(core, 10, 1, 0, "grant", grant("local")), ResultCode::Executed);
    const size_t beforePolling = port.voiceMessages().size();

    const char status[] = R"({"service_id":"SmartCockpit","command_name":"DriveControl","paras":{"action":"status"}})";
    CHECK_EQ(core.onCommand("status-1", status, 20).code, ResultCode::Executed);
    CHECK_EQ(port.voiceMessages().size(), beforePolling);

    CHECK_EQ(send(core, 30, 2, 0, "renew", kLease, 42, 1000, "renew-1"), ResultCode::Executed);
    CHECK_EQ(port.voiceMessages().size(), beforePolling);
}

TEST(accepted_drive_motion_updates_are_silent_during_continuous_turning)
{
    FakePort port;
    TruckCore core(port);
    core.init(0, true, 42);
    core.setCloudSubscribed(true, 0);

    CHECK_EQ(send(core, 10, 1, 0, "grant", grant("dispatcher")), ResultCode::Executed);
    CHECK_EQ(send(core, 20, 2, 0, "arm", kLease), ResultCode::Executed);
    const size_t beforeMotion = port.voiceMessages().size();

    CHECK_EQ(send(core, 30, 3, 0, "motion", move(30)), ResultCode::Executed);
    const std::string turn = std::string(kLease) +
        ",\"throttle\":0,\"steer\":45,\"duration_ms\":500";
    CHECK_EQ(send(core, 40, 4, 0, "motion", turn), ResultCode::Executed);
    CHECK_EQ(port.voiceMessages().size(), beforeMotion);
}

TEST(rejected_drive_motion_still_reports_a_rejection)
{
    FakePort port;
    TruckCore core(port);
    core.init(0, true, 42);
    core.setCloudSubscribed(true, 0);

    CHECK_EQ(send(core, 10, 1, 0, "motion", move(30), 42, 1000, "rejected-motion"), ResultCode::Rejected);
    CHECK_EQ(port.voiceMessages().size(), 1u);
    CHECK_EQ(static_cast<uint8_t>(port.voiceMessages().back()),
             static_cast<uint8_t>(VoiceFeedbackMessage::CommandRejected));
}

}  // namespace

TEST(managed_drive_excludes_legacy_and_second_owner_then_stops_on_deadline)
{
    FakePort port;
    TruckCore core(port);
    core.init(0, true, 42);
    core.setCloudSubscribed(true, 0);

    CHECK_EQ(core.onCommand("old", kLegacyArm, 1).code, ResultCode::Rejected);
    CHECK(!core.onCanFrame(*encodeCan(MotorCan{MotorCanAction::UnlockAndMove, 40, 0, 5}), 2));
    CHECK_EQ(send(core, 10, 1, 0, "grant", grant("local")), ResultCode::Executed);
    CHECK_EQ(send(core, 20, 2, 0, "grant", grant("dispatcher")), ResultCode::Rejected);
    CHECK_EQ(send(core, 30, 2, 0, "arm", kLease), ResultCode::Executed);
    CHECK_EQ(send(core, 1000, 3, 0, "motion", move(30)), ResultCode::Executed);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 30);
    CHECK_EQ(send(core, 1450, 3, 0, "motion", move(60)), ResultCode::Rejected);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 30);
    CHECK_EQ(send(core, 1480, 4, 0, "renew", kLease), ResultCode::Executed);
    core.tick(1500);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 0);
    CHECK(!(port.outputs().lampMask & static_cast<uint8_t>(Lamp::Lock)));
    core.tick(6480);
    CHECK_EQ(send(core, 6481, 5, 0, "arm", kLease), ResultCode::Rejected);

    CHECK_EQ(send(core, 6490, 5, 1, "grant", grant("dispatcher")), ResultCode::Executed);
    CHECK(port.lastReceipt().find("\"owner\":\"dispatcher\"") != std::string::npos);
    CHECK(port.lastReceipt().find("\"MotorArmed\":false") != std::string::npos);
    CHECK_EQ(send(core, 6491, 6, 1, "arm", kLease), ResultCode::Executed);
    core.setCloudSubscribed(false, 6492);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 0);
    CHECK(port.outputs().lampMask & static_cast<uint8_t>(Lamp::Lock));
}

TEST(managed_stop_invalidates_queued_grant_and_interlock_resists_legacy_clear)
{
    FakePort port;
    TruckCore core(port);
    core.init(100, true, 42);
    core.setCloudSubscribed(true, 100);
    CHECK_EQ(core.onCommand("stop", kLegacyStop, 101).code, ResultCode::Executed);
    CHECK_EQ(send(core, 102, 1, 0, "grant", grant("dispatcher")), ResultCode::Rejected);
    CHECK_EQ(send(core, 103, 1, 1, "grant", grant("dispatcher"), 41), ResultCode::Rejected);
    CHECK_EQ(send(core, 103, 1, 1, "grant", grant("dispatcher"), 42, 0), ResultCode::Rejected);
    CHECK_EQ(send(core, 104, 1, 1, "grant", grant("dispatcher")), ResultCode::Executed);
    CHECK_EQ(core.onCommand("alarm", kAlarm, 105).code, ResultCode::Executed);
    CHECK_EQ(core.onCommand("idle", kIdle, 106).code, ResultCode::Rejected);
    CHECK_EQ(send(core, 107, 2, 2, "arm", kLease), ResultCode::Rejected);
    CHECK_EQ(send(core, 108, 2, 2, "clear_hold"), ResultCode::Executed);
    CHECK_EQ(send(core, 109, 1, 3, "grant", grant("dispatcher")), ResultCode::Rejected);
    CHECK_EQ(send(core, 110, 3, 3, "grant", grant("local")), ResultCode::Executed);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 0);
}

TEST(managed_drive_keeps_lease_while_armed_after_the_motion_stops)
{
    FakePort port;
    TruckCore core(port);
    core.init(0, true, 42);
    core.setCloudSubscribed(true, 0);

    CHECK_EQ(send(core, 10, 1, 0, "grant", grant("local")), ResultCode::Executed);
    CHECK_EQ(send(core, 3000, 2, 0, "renew", kLease), ResultCode::Executed);
    CHECK_EQ(send(core, 6100, 3, 0, "arm", kLease), ResultCode::Executed);
    CHECK_EQ(send(core, 7601, 4, 0, "motion", move(30), 42, 1501), ResultCode::Rejected);
    CHECK_EQ(send(core, 8100, 4, 0, "motion", move(30)), ResultCode::Executed);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 30);
    core.tick(8600);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 0);
    CHECK(!(port.outputs().lampMask & static_cast<uint8_t>(Lamp::Lock)));
    core.tick(13100);
    CHECK(port.outputs().lampMask & static_cast<uint8_t>(Lamp::Lock));
    CHECK_EQ(send(core, 13101, 5, 0, "renew", kLease), ResultCode::Rejected);

    CHECK_EQ(send(core, 13110, 5, 1, "grant", grant("dispatcher")), ResultCode::Executed);
    CHECK(port.lastReceipt().find("\"lease_ms\":5000") != std::string::npos);
    CHECK_EQ(send(core, 18110, 6, 1, "arm", kLease), ResultCode::Rejected);
}

TEST(managed_drive_wrap_and_fail_closed_epoch)
{
    FakePort port;
    TruckCore core(port);
    const uint32_t initial = 0xfffffff0;
    core.init(initial, true, 42);
    core.setCloudSubscribed(true, initial);
    CHECK_EQ(send(core, initial, 1, 0, "grant", grant("local")), ResultCode::Executed);
    CHECK_EQ(send(core, 10, 2, 0, "arm", kLease), ResultCode::Executed);
    CHECK_EQ(send(core, 20, 3, 0, "motion", move(30)), ResultCode::Executed);
    core.tick(520);
    CHECK_EQ(port.outputs().rightWheel.powerPct, 0);

    TruckCore unavailable(port);
    unavailable.init(0, true, 0);
    unavailable.setCloudSubscribed(true, 0);
    CHECK_EQ(send(unavailable, 1, 1, 0, "grant", grant("local")), ResultCode::Rejected);
    CHECK_EQ(unavailable.onCommand("arm", kLegacyArm, 1).code, ResultCode::Rejected);
}

TEST(managed_tablet_alarm_test_requires_locked_drive_and_can_be_stopped_twice)
{
    FakePort port;
    TruckCore core(port);
    core.init(0, true, 42);
    core.setCloudSubscribed(true, 0);
    CHECK_EQ(send(core, 1, 1, 0, "grant", grant("local")), ResultCode::Executed);
    CHECK_EQ(core.onCommand("test", kTestAlarm, 2).code, ResultCode::Executed);
    CHECK(port.outputs().beeperOn);
    CHECK_EQ(port.outputs().ambient, AmbientMode::HoldAllOn);
    CHECK_EQ(send(core, 3, 2, 0, "arm", kLease), ResultCode::Rejected);
    CHECK_EQ(core.onCommand("off", kIdle, 4).code, ResultCode::Executed);
    CHECK_EQ(core.onCommand("again", kIdle, 5).code, ResultCode::Executed);
    CHECK(!port.outputs().beeperOn);
    CHECK_EQ(port.outputs().ambient, AmbientMode::Flow);
    CHECK(port.outputs().lampMask & static_cast<uint8_t>(Lamp::Lock));
    CHECK_EQ(send(core, 6, 3, 0, "arm", kLease), ResultCode::Executed);
    CHECK_EQ(core.onCommand("armed", kTestAlarm, 7).code, ResultCode::Rejected);
    CHECK(!port.outputs().beeperOn);
}

TEST(managed_safety_alarm_preempts_tablet_test_and_resists_both_off_commands)
{
    FakePort port;
    TruckCore core(port);
    core.init(0, true, 42);
    core.setCloudSubscribed(true, 0);
    constexpr auto load = R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"LOAD","alarm":false}})";
    constexpr auto mute = R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":false}})";
    CHECK_EQ(core.onCommand("load", load, 1).code, ResultCode::Executed);
    CHECK_EQ(core.onCommand("busy", kTestAlarm, 2).code, ResultCode::Rejected);
    CHECK_EQ(core.onCommand("idle", kIdle, 3).code, ResultCode::Executed);
    CHECK_EQ(core.onCommand("test", kTestAlarm, 4).code, ResultCode::Executed);
    CHECK_EQ(core.onCommand("risk", kSafetyAlarm, 5).code, ResultCode::Executed);
    CHECK_EQ(core.onCommand("off", kIdle, 6).code, ResultCode::Rejected);
    CHECK_EQ(core.onCommand("mute", mute, 7).code, ResultCode::Executed);
    CHECK_EQ(core.onCommand("test", kTestAlarm, 8).code, ResultCode::Rejected);
    CHECK(port.outputs().beeperOn);
    CHECK_EQ(port.outputs().ambient, AmbientMode::HoldAllOn);
    CHECK_EQ(send(core, 9, 1, 1, "clear_hold"), ResultCode::Executed);
    CHECK(!port.outputs().beeperOn);
    CHECK(port.outputs().lampMask & static_cast<uint8_t>(Lamp::Lock));
}
