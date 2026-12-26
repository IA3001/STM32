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

TEST(speed_limit_clips_the_throttle_before_differential_mixing_and_each_wheel_after_it)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    core.onCommand("policy", policy(true, true, 40), 0);

    // 油门 60 被裁到 40（SpeedPct）；左 = 40 + (−20) = 20，右 = 40 − (−20) = 60 再裁到 40。
    const CommandOutcome outcome = motion(core, 60, -20, 500, 10);

    CHECK_EQ(outcome.code, ResultCode::Executed);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 20}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Forward, 40}));
}

TEST(steering_alone_is_also_clipped_to_the_speed_limit)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    core.onCommand("policy", policy(true, true, 40), 0);

    // 油门 0、右转 100：左 = 100 裁到 40，右 = −100 裁到 −40。
    motion(core, 0, 100, 500, 10);

    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 40}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Reverse, 40}));
}

TEST(a_lower_speed_limit_applies_at_once_to_motion_already_in_progress)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);
    motion(core, 60, 0, 500, 10);
    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 60}));

    core.onCommand("policy", policy(true, true, 40), 100);

    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Forward, 40}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Forward, 40}));
}

TEST(a_negative_throttle_drives_both_wheels_in_reverse)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    enable(core, true, 0);

    motion(core, -60, 0, 500, 10);

    CHECK_EQ(port.outputs().leftWheel, (WheelOutput{Direction::Reverse, 60}));
    CHECK_EQ(port.outputs().rightWheel, (WheelOutput{Direction::Reverse, 60}));
}

TEST(headlight_turns_on_at_or_below_30_percent_and_stays_on_until_40)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    CHECK_EQ(port.outputs().lampMask, 2);  // 上电时前照灯灭，只有锁定灯

    core.onLightSample(62, 10);
    CHECK_EQ(port.outputs().lampMask, 2);

    core.onLightSample(40, 20);  // 关灯阈值：灭
    CHECK_EQ(port.outputs().lampMask, 2);

    core.onLightSample(30, 30);  // 开灯阈值：亮
    CHECK_EQ(port.outputs().lampMask, 3);

    core.onLightSample(35, 40);  // 两个阈值之间保持亮
    CHECK_EQ(port.outputs().lampMask, 3);

    core.onLightSample(39, 50);
    CHECK_EQ(port.outputs().lampMask, 3);

    core.onLightSample(40, 60);  // 关灯阈值：灭
    CHECK_EQ(port.outputs().lampMask, 2);

    core.onLightSample(35, 70);  // 两个阈值之间保持灭
    CHECK_EQ(port.outputs().lampMask, 2);
}

TEST(turning_auto_headlight_off_freezes_the_headlight_in_its_current_state)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onLightSample(30, 10);
    CHECK_EQ(port.outputs().lampMask, 3);

    core.onCommand("policy", policy(false, true, 100), 20);
    CHECK_EQ(port.outputs().lampMask, 3);  // 保持亮

    core.onLightSample(100, 30);
    CHECK_EQ(port.outputs().lampMask, 3);  // 自动策略已关闭，不再跟随光照
}

TEST(with_auto_headlight_off_a_dark_reading_does_not_turn_the_headlight_on)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onCommand("policy", policy(false, true, 100), 0);

    core.onLightSample(0, 10);

    CHECK_EQ(port.outputs().lampMask, 2);  // 保持灭
}

TEST(turning_auto_headlight_back_on_applies_the_current_light_reading_at_once)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onCommand("policy", policy(false, true, 100), 0);
    core.onLightSample(20, 10);
    CHECK_EQ(port.outputs().lampMask, 2);

    core.onCommand("policy", policy(true, true, 100), 20);

    CHECK_EQ(port.outputs().lampMask, 3);  // 不等下一次采样
}

TEST(fan_follows_a_linear_curve_between_30_and_45_degrees)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 0}));
    CHECK_EQ(port.outputs().lampMask, 2);  // 风冷灯灭

    core.onClimateSample(climate(300, 56), 10);  // 30.0 °C 起转温度：仍为 0
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 0}));
    CHECK_EQ(port.outputs().lampMask, 2);

    core.onClimateSample(climate(310, 56), 20);  // 31.0 °C：100 × 1 / 15 = 6.67 → 7
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 7}));
    CHECK_EQ(port.outputs().lampMask, 10);  // 锁定灯 2 + 风冷灯 8

    core.onClimateSample(climate(330, 56), 30);  // 33.0 °C：20
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 20}));

    core.onClimateSample(climate(370, 56), 40);  // 37.0 °C：46.67 → 47
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 47}));

    core.onClimateSample(climate(450, 56), 50);  // 45.0 °C 满速
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 100}));

    core.onClimateSample(climate(500, 56), 60);  // 超过满速温度仍为 100
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 100}));

    core.onClimateSample(climate(250, 56), 70);  // 25.0 °C：停转，风冷灯灭
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 0}));
    CHECK_EQ(port.outputs().lampMask, 2);
}

TEST(fan_curve_rounds_to_the_nearest_percent_for_fractional_degrees)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    core.onClimateSample(climate(305, 56), 10);  // 30.5 °C：100 × 0.5 / 15 = 3.33 → 3
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 3}));

    core.onClimateSample(climate(315, 56), 20);  // 31.5 °C：恰好了 10
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 10}));

    core.onClimateSample(climate(449, 56), 30);  // 44.9 °C：99.33 → 99
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 99}));
}

TEST(turning_auto_fan_off_freezes_the_fan_output)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onClimateSample(climate(370, 56), 10);
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 47}));

    core.onCommand("policy", policy(true, false, 100), 20);
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 47}));  // 保持

    core.onClimateSample(climate(500, 56), 30);
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 47}));  // 不再跟随温度

    core.onClimateSample(climate(200, 56), 40);
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 47}));
}

TEST(turning_auto_fan_back_on_applies_the_current_temperature_at_once)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onCommand("policy", policy(true, false, 100), 0);
    core.onClimateSample(climate(500, 56), 10);
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 0}));  // 自动策略关闭：不转

    core.onCommand("policy", policy(true, true, 100), 20);

    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 100}));  // 不等下一次采样
}

TEST(an_invalid_climate_sample_keeps_the_last_valid_temperature)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    core.onClimateSample(climate(370, 56), 10);
    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 47}));

    ClimateSample corrupted;
    corrupted.valid = false;
    corrupted.tempDeciC = 500;  // 校验失败的读数里可能是任何值
    corrupted.humidityPct = 100;
    core.onClimateSample(corrupted, 20);

    CHECK_EQ(port.outputs().fan, (FanOutput{Direction::Forward, 47}));
}
