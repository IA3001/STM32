#include "fake_port.hpp"

using namespace smartmine;
using smartmine::test::FakePort;

TEST(properties_report_omits_climate_until_valid_and_keeps_the_last_valid_sample)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onLightSample(62, 1);
    core.onClimateSample({false, 500, 100}, 2);
    core.reportProperties(3);
    CHECK_EQ(port.lastReport(),
             R"({"services":[{"service_id":"SmartCockpit","properties":{"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false}}]})");

    core.onClimateSample({true, 234, 56}, 4);
    core.onClimateSample({false, 500, 100}, 5);
    core.reportProperties(6);
    CHECK_EQ(port.lastReport(),
             R"({"services":[{"service_id":"SmartCockpit","properties":{"Temp":23.4,"Humi":56,"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false}}]})");

    core.onClimateSample({true, -5, 100}, 7);
    core.reportProperties(8);
    CHECK_EQ(port.lastReport(),
             R"({"services":[{"service_id":"SmartCockpit","properties":{"Temp":-0.5,"Humi":100,"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false}}]})");
}

TEST(properties_track_limited_motion_watchdog_and_cloud_subscription)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.setCloudSubscribed(true, 1);
    CHECK_EQ(port.outputs().lampMask, 18);
    core.onLightSample(10, 2);
    core.onClimateSample({true, 450, 56}, 3);
    CHECK(core.onCanFrame(test::canFrame(0x1ABCDE03, "010028"), 4));
    CHECK(core.onCanFrame(test::canFrame(0x1ABCDE02, "01C40005"), 5));
    core.reportProperties(504);
    CHECK_EQ(port.lastReport(),
             R"({"services":[{"service_id":"SmartCockpit","properties":{"Temp":45.0,"Humi":56,"LightPct":10,"AmbientOn":true,"MotorArmed":true,"SpeedPct":-40,"FanPct":100,"ActuatorMode":"LOAD","SafetyHold":false,"LampMask":29,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false}}]})");
    // 被拒的采样不应阻断独立的 500 ms 看门狗。
    core.onClimateSample({false, 200, 100}, 505);
    CHECK_EQ(port.outputs().leftWheel, WheelOutput{});
    core.reportProperties(505);
    CHECK_EQ(port.lastReport(),
             R"({"services":[{"service_id":"SmartCockpit","properties":{"Temp":45.0,"Humi":56,"LightPct":10,"AmbientOn":true,"MotorArmed":true,"SpeedPct":0,"FanPct":100,"ActuatorMode":"LOAD","SafetyHold":false,"LampMask":29,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false}}]})");
    core.setCloudSubscribed(false, 506);
    CHECK_EQ(port.outputs().lampMask, 13);
    CHECK(core.onCanFrame(test::canFrame(0x1ABCDE03, "030128"), 507));
    core.reportProperties(508);
    CHECK_EQ(port.lastReport(),
             R"({"services":[{"service_id":"SmartCockpit","properties":{"Temp":45.0,"Humi":56,"LightPct":10,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":100,"ActuatorMode":"ALARM","SafetyHold":true,"LampMask":11,"BuzzerEnabled":false,"BuzzerActive":true,"BuzzerAlarmActive":true}}]})");
}
