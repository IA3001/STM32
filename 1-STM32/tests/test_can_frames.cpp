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
    CHECK_EQ(encodeCan(AmbientCan{true}).data[0], 1);
}

TEST(motor_can_decodes_signed_bytes_and_uses_the_same_watchdog_and_lock_as_mqtt)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    const CanFrame reverse = canFrame(0x1ABCDE02, "01C4CE03");
    const auto encoded = encodeCan(MotorCan{true, -60, -50, 3});
    CHECK(encoded.has_value());
    CHECK_EQ(encoded->id, reverse.id);
    CHECK(encoded->extended && !encoded->remote);
    CHECK_EQ(encoded->size, reverse.size);
    CHECK(std::string_view(reinterpret_cast<const char *>(encoded->data), encoded->size) ==
          std::string_view(reinterpret_cast<const char *>(reverse.data), reverse.size));
    CHECK(!encodeCan(MotorCan{true, -101, 0, 1}));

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
