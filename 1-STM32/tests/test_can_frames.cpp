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
