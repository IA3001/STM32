#include "fake_port.hpp"

// 边缘自治：前照灯滞回、风扇曲线、EdgePolicy 开关与限速裁剪。只经硬件端口接缝观察。

using namespace smartmine;
using smartmine::test::FakePort;

namespace {

CommandOutcome enable(TruckCore &core, bool armed, uint32_t nowMs)
{
    return core.onCommand("enable",
                          armed ? R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})"
                                : R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":false}})",
                          nowMs);
}

CommandOutcome motion(TruckCore &core, int throttle, int steer, int durationMs, uint32_t nowMs)
{
    char json[160];
    std::snprintf(json, sizeof(json),
                  "{\"service_id\":\"SmartCockpit\",\"command_name\":\"VehicleMotion\","
                  "\"paras\":{\"throttle\":%d,\"steer\":%d,\"duration_ms\":%d}}",
                  throttle, steer, durationMs);
    return core.onCommand("motion", json, nowMs);
}

// 构造一条 EdgePolicy 命令载荷，三个参数必须同时给全。
std::string policy(bool autoHeadlight, bool autoFan, int speedLimitPct)
{
    char json[160];
    std::snprintf(json, sizeof(json),
                  "{\"service_id\":\"SmartCockpit\",\"command_name\":\"EdgePolicy\","
                  "\"paras\":{\"auto_headlight\":%s,\"auto_fan\":%s,\"speed_limit_pct\":%d}}",
                  autoHeadlight ? "true" : "false", autoFan ? "true" : "false", speedLimitPct);
    return json;
}

// 一次有效的 DHT11 采样，温度用摄氏度乘以 10 表示。
ClimateSample climate(int tempDeciC, int humidityPct)
{
    ClimateSample sample;
    sample.valid = true;
    sample.tempDeciC = static_cast<int16_t>(tempDeciC);
    sample.humidityPct = static_cast<uint8_t>(humidityPct);
    return sample;
}

}  // 匿名命名空间

TEST(edge_policy_is_accepted_and_echoes_all_three_parameters)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    const CommandOutcome outcome = core.onCommand(
        "req-20",
        R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":40}})",
        10);

    CHECK_EQ(outcome.code, ResultCode::Executed);
    CHECK_EQ(outcome.commandName, "EdgePolicy");
    CHECK_EQ(port.lastReceipt(),
             R"({"result_code":0,"paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":40}})");
}
