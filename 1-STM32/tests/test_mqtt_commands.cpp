#include "fake_port.hpp"

// SmartCockpit 五条下行命令的校验（契约 2.3 的四条规则）与回执序列化。
// 校验失败的报文一律回 {"result_code":1}，并且不改变任何状态。

using namespace smartmine;
using smartmine::test::FakePort;

namespace {

struct Sent {
    CommandOutcome outcome;
    std::string receipt;
    int applies;  // 端口收到 applyOutputs 的次数，init 本身算一次
};

// 在刚上电的核心上发送一条命令，观察回执和端口调用。
Sent sendOnFreshCore(std::string_view json)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    const CommandOutcome outcome = core.onCommand("req-42", json, 10);
    return {outcome, port.lastReceipt(), port.applyCount()};
}

}  // 匿名命名空间

// 断言一条报文被按参数校验失败拒绝，且没有触碰任何执行器。
#define CHECK_INVALID(json)                                                     \
    do {                                                                        \
        const Sent sent = sendOnFreshCore(json);                                \
        const bool ok = sent.outcome.code == ResultCode::Invalid &&             \
                        sent.outcome.commandName.empty() && sent.applies == 1 && \
                        sent.receipt == R"({"result_code":1})";                 \
        ::smartmine::test::record(ok, ok ? std::string()                        \
                                         : std::string("应被拒绝: ") + (json) +  \
                                               "，实际回执 " + sent.receipt,     \
                                  __FILE__, __LINE__);                          \
    } while (false)

TEST(ambient_strip_with_on_as_a_string_is_rejected)
{
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":"true"}})");
}

TEST(car_enable_with_armed_as_a_number_is_rejected)
{
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":1}})");
}

TEST(vehicle_motion_with_throttle_out_of_range_is_rejected)
{
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":150,"steer":0,"duration_ms":300}})");
}

TEST(actuator_action_with_an_undefined_mode_is_rejected)
{
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"STOP","alarm":true}})");
}

TEST(invalid_actuator_actions_preserve_an_active_safety_hold_and_its_outputs)
{
    constexpr std::string_view invalidParas[] = {
        R"({"mode":"STOP","mode":"IDLE","alarm":false})",
        R"({"mode":1,"alarm":false,"mode":"LOAD"})",
        R"({"mode":"IDLE","mode":"STOP","alarm":false})",
        R"({"mode":"IDLE","mode":"IDLE","alarm":false})",
        R"({"mode":"IDLE","alarm":false,"alarm":true})",
        R"({"mode":"IDLE","alarm":1,"alarm":false})",
        R"({"mode":"STOP","alarm":false})",
    };

    for (const std::string_view paras : invalidParas) {
        FakePort port;
        TruckCore core(port);
        core.init(0);
        CHECK_EQ(core.onCommand(
            "hold", R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true}})", 10).code,
            ResultCode::Executed);
        // 保持在同一蜂鸣器脉冲内，只观察命令本身的影响。
        core.reportProperties(10);
        const auto heldReport = port.lastReport();
        const auto heldOutputs = port.outputs();
        const int applies = port.applyCount();
        CHECK(heldReport.find(R"("SafetyHold":true)") != std::string::npos);
        CHECK_EQ(heldOutputs.beeperOn, true);
        CHECK_EQ(heldOutputs.ambient, AmbientMode::HoldAllOn);

        const std::string json =
            R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":)" + std::string(paras) + "}";
        CHECK_EQ(core.onCommand("invalid", json, 20).code, ResultCode::Invalid);
        CHECK_EQ(port.lastReceipt(), R"({"result_code":1})");
        core.reportProperties(20);
        CHECK_EQ(port.lastReport(), heldReport);
        CHECK_EQ(port.outputs(), heldOutputs);
        CHECK_EQ(port.applyCount(), applies);
    }
}

TEST(edge_policy_with_speed_limit_below_20_is_rejected)
{
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":10}})");
}

TEST(rule_1_the_payload_must_be_exactly_one_well_formed_json_object)
{
    CHECK_INVALID("");                       // 空
    CHECK_INVALID("not json");
    CHECK_INVALID("[1,2]");                  // 不是对象
    CHECK_INVALID("true");
    CHECK_INVALID(R"({"service_id":"SmartCockpit",)");             // 没写完
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true},})");  // 尾随逗号
    CHECK_INVALID(R"({'service_id':'SmartCockpit','command_name':'CarEnable','paras':{'armed':true}})");   // 单引号
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}} x)");  // 多余内容
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":tru}})");    // 字面量拼错
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":01}})");     // 前导零
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEn\x61ble","paras":{"armed":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true},})");
    // 带空白时的同类错误同样要拒绝
    CHECK_INVALID(R"({ "service_id" : "SmartCockpit" ,"command_name" : "CarEnable" ,"paras" : { "armed" : true } , })");
    CHECK_INVALID(R"({ "service_id" : "SmartCockpit" "command_name" : "CarEnable" , "paras" : { "armed" : true } })");
    CHECK_INVALID(R"({ "service_id" : "SmartCockpit" , "command_name" "CarEnable" , "paras" : { "armed" : true } })");
    CHECK_INVALID(R"({ "service_id" : "SmartCockpit" , "command_name" : "CarEnable" , "paras" : { "armed" true } })");
    CHECK_INVALID(R"({ "service_id" : "SmartCockpit" , "command_name" : "CarEnable" , "paras" : { "armed" : true "extra" : 1 } })");
    CHECK_INVALID(R"({ "service_id" : "SmartCockpit" , "command_name" : "CarEnable" , "paras" : { "armed" : tru } })");
    CHECK_INVALID(R"({ "service_id" : "SmartCockpit" , "command_name" : "CarEnable" , "paras" : { "armed" : true } )");
}

TEST(rule_1_the_top_level_has_exactly_three_fields)
{
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true},"extra":1})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable"})");                  // 缺 paras
    CHECK_INVALID(R"({"command_name":"CarEnable","paras":{"armed":true}})");                       // 缺 service_id
    CHECK_INVALID(R"({"service_id":"SmartCockpit","paras":{"armed":true}})");                      // 缺 command_name
    CHECK_INVALID(R"({"service_id":"SmartCockpit","service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","command_name":"CarEnable","paras":{"armed":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true},"paras":{"armed":false}})");
    CHECK_INVALID("{}");
}

TEST(rule_2_the_service_must_be_smartcockpit_and_the_command_supported)
{
    CHECK_INVALID(R"({"service_id":"Other","command_name":"CarEnable","paras":{"armed":true}})");
    CHECK_INVALID(R"({"service_id":"smartcockpit","command_name":"CarEnable","paras":{"armed":true}})");
    CHECK_INVALID(R"({"service_id":123,"command_name":"CarEnable","paras":{"armed":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"Foo","paras":{"armed":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"carenable","paras":{"armed":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":7,"paras":{"armed":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"Light","paras":{"on":true}})");  // 课程版的命令名
}

TEST(rule_3_paras_holds_exactly_the_defined_parameters)
{
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":true})");     // 不是对象
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true,"x":1}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"on":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true,"armed":false}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":300,"boost":false}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"LOAD"}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"alarm":false}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100,"on":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":[40],"steer":0,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":{"v":40},"steer":0,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":300,}})");  // 尾随逗号
}

TEST(rule_4_each_parameter_must_have_the_json_type_and_range_defined_by_the_contract)
{
    // int 只认不带小数点和指数的十进制整数。
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":"40","steer":0,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40.0,"steer":0,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40.5,"steer":0,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":4e1,"steer":0,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":99999999999,"steer":0,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":true,"steer":0,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":null,"steer":0,"duration_ms":300}})");
    // 取值范围：throttle/steer −100..100，duration_ms 100..2000。
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":-101,"steer":0,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":0,"steer":101,"duration_ms":300}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":99}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":2001}})");
    // boolean 只认 true/false 字面量。
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":"false"}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":0}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":null}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"LOAD","alarm":"true"}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"load","alarm":true}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":1,"alarm":true}})");
    // speed_limit_pct 20..100。
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":19}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":101}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":false,"speed_limit_pct":4.0}})");
}

TEST(field_order_and_whitespace_do_not_matter_and_paras_may_come_first)
{
    const Sent sent = sendOnFreshCore(
        " { \"paras\" : { \"armed\" : true } , \"command_name\" : \"CarEnable\" , \"service_id\" : \"SmartCockpit\" } ");

    CHECK_EQ(sent.outcome.code, ResultCode::Executed);
    CHECK_EQ(sent.receipt, R"({"result_code":0,"paras":{"armed":true}})");

    const Sent pretty = sendOnFreshCore(
        R"({
	"service_id":	"SmartCockpit",
	"command_name": "CarEnable",
	"paras": {"armed": false}
})");
    CHECK_EQ(pretty.outcome.code, ResultCode::Executed);
    CHECK_EQ(pretty.receipt, R"({"result_code":0,"paras":{"armed":false}})");
}

TEST(the_boundaries_of_every_range_are_accepted)
{
    const Sent motion = sendOnFreshCore(
        R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":-100,"steer":100,"duration_ms":2000}})");
    CHECK_EQ(motion.outcome.code, ResultCode::Rejected);  // 未解锁：入参合法但被状态拒绝
    CHECK_EQ(motion.receipt, R"({"result_code":2})");

    const Sent minimum = sendOnFreshCore(
        R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":0,"steer":-100,"duration_ms":100}})");
    CHECK_EQ(minimum.outcome.code, ResultCode::Rejected);

    const Sent limit = sendOnFreshCore(
        R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":false,"auto_fan":false,"speed_limit_pct":20}})");
    CHECK_EQ(limit.outcome.code, ResultCode::Executed);
    CHECK_EQ(limit.receipt, R"({"result_code":0,"paras":{"auto_headlight":false,"auto_fan":false,"speed_limit_pct":20}})");
}

TEST(vehicle_motion_without_duration_is_a_latched_velocity_update)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    CHECK_EQ(core.onCommand("arm", R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})", 10).code,
             ResultCode::Executed);
    const auto moving = core.onCommand(
        "move", R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0}})", 20);
    CHECK_EQ(moving.code, ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"throttle":40,"steer":0}})");
    const auto movingOutputs = port.outputs();
    core.tick(5000);
    CHECK_EQ(port.outputs(), movingOutputs);
    CHECK(movingOutputs.leftWheel.powerPct != 0);

    const auto changed = core.onCommand(
        "turn", R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":20}})", 5010);
    CHECK_EQ(changed.code, ResultCode::Executed);
    CHECK(port.outputs().leftWheel.powerPct != movingOutputs.leftWheel.powerPct ||
          port.outputs().rightWheel.powerPct != movingOutputs.rightWheel.powerPct);

    CHECK_EQ(core.onCommand(
        "stop", R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":0,"steer":0}})", 5020).code,
             ResultCode::Executed);
    CHECK_EQ(port.outputs().leftWheel.powerPct, 0);
    CHECK_EQ(port.outputs().rightWheel.powerPct, 0);
}

TEST(the_receipt_is_published_under_the_same_request_id_as_the_request)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    core.onCommand("A09-_z", R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})", 10);
    core.onCommand("second-id", R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})", 20);

    CHECK_EQ(port.receipts().size(), 2u);
    CHECK_EQ(port.receipts()[0].first, "A09-_z");
    CHECK_EQ(port.receipts()[1].first, "second-id");
}

TEST(buzzer_mqtt_requires_one_boolean_parameter)
{
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":1}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":"false"}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":true,"enabled":false}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":true,"mode":"IDLE"}})");
    CHECK_INVALID(R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{}})");
}

TEST(buzzer_mqtt_returns_the_request_and_shares_the_manual_state_with_can)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    constexpr auto enable = R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":true}})";
    constexpr auto disable = R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":false}})";
    CHECK_EQ(core.onCommand("buzzer-on", enable, 1).code, ResultCode::Executed);
    CHECK_EQ(port.receipts().back().first, "buzzer-on");
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"enabled":true}})");
    CHECK(port.outputs().beeperOn);

    core.reportProperties(201);
    CHECK(!port.outputs().beeperOn);
    CHECK(port.lastReport().find(R"("BuzzerEnabled":true,"BuzzerActive":true,"BuzzerAlarmActive":false)") != std::string::npos);
    CHECK_EQ(core.onCommand("duplicate", enable, 202).code, ResultCode::Executed);
    CHECK(!port.outputs().beeperOn);
    core.tick(501);
    CHECK(port.outputs().beeperOn);
    CHECK(core.onCanFrame(test::canFrame(kBuzzerCanId, "00"), 502));
    CHECK(!port.outputs().beeperOn);

    CHECK(core.onCanFrame(test::canFrame(kBuzzerCanId, "01"), 503));
    CHECK(port.outputs().beeperOn);
    CHECK_EQ(core.onCommand("buzzer-off", disable, 504).code, ResultCode::Executed);
    CHECK_EQ(port.receipts().back().first, "buzzer-off");
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"enabled":false}})");
    CHECK(!port.outputs().beeperOn);
}
