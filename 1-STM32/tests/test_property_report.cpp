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
             R"({"services":[{"service_id":"SmartCockpit","properties":{"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2}}]})");

    core.onClimateSample({true, 234, 56}, 4);
    core.onClimateSample({false, 500, 100}, 5);
    core.reportProperties(6);
    CHECK_EQ(port.lastReport(),
             R"({"services":[{"service_id":"SmartCockpit","properties":{"Temp":23.4,"Humi":56,"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2}}]})");

    core.onClimateSample({true, -5, 100}, 7);
    core.reportProperties(8);
    CHECK_EQ(port.lastReport(),
             R"({"services":[{"service_id":"SmartCockpit","properties":{"Temp":-0.5,"Humi":100,"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2}}]})");
}
