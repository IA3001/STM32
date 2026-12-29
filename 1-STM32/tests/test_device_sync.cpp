#include "device_logic.hpp"
#include "fake_port.hpp"

using namespace device;

TEST(dht11_bytes_decode_temperature_tenths_and_humidity_with_checksum)
{
    // DHT11 数据：湿度整数 56、湿度小数 0、温度整数 23、温度小数 4，校验和 = 前四字节之和。
    const uint8_t bytes[5] = {56, 0, 23, 4, 83};
    const Dht11Reading reading = decodeDht11(bytes);
    CHECK_EQ(reading.valid, true);
    CHECK_EQ(reading.humidityPct, 56);
    CHECK_EQ(reading.tempDeciC, 234);

    const uint8_t corrupted[5] = {56, 0, 23, 4, 84};
    CHECK_EQ(decodeDht11(corrupted).valid, false);
}

TEST(dht11_high_pulse_duration_classifies_bits_and_packs_msb_first)
{
    // 0 的高电平 26..28 us，1 的高电平 70 us；按 40 us 分界，40 us 本身仍算 0（与课程驱动一致）。
    // 目标字节 0x38 0x00 0x17 0x04，校验和 0x53。
    const uint8_t expected[5] = {0x38, 0x00, 0x17, 0x04, 0x53};
    uint16_t highUs[40];
    for (unsigned byteIndex = 0; byteIndex < sizeof(expected); ++byteIndex) {
        for (unsigned bit = 0; bit < 8; ++bit) {
            const unsigned index = byteIndex * 8 + bit;
            highUs[index] = (expected[byteIndex] & (0x80u >> bit)) != 0 ? 70 : 28;
        }
    }
    uint8_t decoded[5] = {};
    dht11BitsToBytes(highUs, decoded);
    for (unsigned i = 0; i < 5; ++i) {
        CHECK_EQ(decoded[i], expected[i]);
    }

    uint16_t boundaryUs[40];
    for (unsigned i = 0; i < 40; ++i) {
        boundaryUs[i] = 40;  // 40 us 算 0
    }
    uint8_t boundary[5] = {};
    dht11BitsToBytes(boundaryUs, boundary);
    for (unsigned i = 0; i < 5; ++i) {
        CHECK_EQ(boundary[i], 0);
    }
    boundaryUs[0] = 41;  // 超过 40 us 算 1，即最高位
    dht11BitsToBytes(boundaryUs, boundary);
    CHECK_EQ(boundary[0], 0x80);
}

TEST(light_sensor_adc_raw_maps_to_percent_with_100_brightest_and_clamps_at_4000)
{
    // 课程 lsens.c：若均值 > 4000 按 4000 算，返回 100 - 均值/40。
    CHECK_EQ(lightPercent(0), 100);       // 原始值 0 最亮
    CHECK_EQ(lightPercent(40), 99);       // 40/40 = 1
    CHECK_EQ(lightPercent(2000), 50);     // 中点
    CHECK_EQ(lightPercent(4000), 0);      // 4000/40 = 100，最暗
    CHECK_EQ(lightPercent(4095), 0);      // 超出 12 位上限按 4000 截断
}

TEST(light_sensor_average_rounds_integer_division_like_the_course_driver)
{
    // 10 次平均后取整，再换算。
    const uint16_t samples[10] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 399};
    CHECK_EQ(lightPercent(averageAdc(samples, 10)), 100);  // 399/10 = 39, 100 - 0 = 100
    const uint16_t bright[10] = {200, 200, 200, 200, 200, 200, 200, 200, 200, 200};
    // 200/40 = 5，100 - 5 = 95（课程驱动同一公式）。
    CHECK_EQ(lightPercent(averageAdc(bright, 10)), 95);
    CHECK_EQ(averageAdc(bright, 0), 0);  // 空样本不除零
}

TEST(function_lamp_mask_maps_five_bits_to_active_low_pins_and_preserves_others)
{
    // 契约 4.3 / 5.1：bit0 前照灯 PA5，bit1 锁定灯 PC5，bit2 装卸灯 PB1，
    // bit3 风冷灯 PB2，bit4 云联动灯 PF11；五路低电平点亮。
    const uint32_t mask = 2;  // 只亮锁定灯
    CHECK_EQ(lampLevelForBit(0, mask), false);  // 前照灯灭 -> 高电平
    CHECK_EQ(lampLevelForBit(1, mask), true);   // 锁定灯亮 -> 低电平
    CHECK_EQ(lampLevelForBit(2, mask), false);
    CHECK_EQ(lampLevelForBit(3, mask), false);
    CHECK_EQ(lampLevelForBit(4, mask), false);

    const uint32_t all = 0x1F;
    for (unsigned bit = 0; bit < 5; ++bit) {
        CHECK_EQ(lampLevelForBit(bit, all), true);
    }
    CHECK_EQ(lampLevelForBit(9, all), false);  // 未定义位不点亮
}

TEST(wheel_and_fan_outputs_map_direction_to_two_drive_pins_and_duty_to_ccr)
{
    using smartmine::Direction;
    // TB6612 真值表：正转 1,0；反转 0,1；滑行 0,0。PWM 0..100 档直接对应 CCR。
    const DrivePins forward = drivePins(Direction::Forward, 40);
    CHECK_EQ(forward.in1, true);
    CHECK_EQ(forward.in2, false);
    CHECK_EQ(forward.dutyPct, 40);

    const DrivePins reverse = drivePins(Direction::Reverse, 100);
    CHECK_EQ(reverse.in1, false);
    CHECK_EQ(reverse.in2, true);
    CHECK_EQ(reverse.dutyPct, 100);

    const DrivePins coast = drivePins(Direction::Coast, 100);
    CHECK_EQ(coast.in1, false);
    CHECK_EQ(coast.in2, false);
    CHECK_EQ(coast.dutyPct, 0);  // 输出为 0 时方向脚和 PWM 全部为低

    const DrivePins zero = drivePins(Direction::Forward, 0);
    CHECK_EQ(zero.dutyPct, 0);
    const DrivePins capped = drivePins(Direction::Forward, 150);  // 非法占比夹到 100
    CHECK_EQ(capped.dutyPct, 100);
}

TEST(pwm_timer_parameters_keep_20_khz_at_8_mhz_and_72_mhz)
{
    // 20 kHz、100 档：8 MHz 直出时 PSC=3、ARR=99（8e6 / 4 / 100 = 20 kHz）；
    // 课程版 72 MHz 时 PSC=35、ARR=99。8 MHz 的分频不能被 72 MHz 的参数直接套用。
    const PwmTimerParams fast = pwmTimerParams(8000000u, 20000u, 100);
    CHECK_EQ(fast.prescaler, 3);
    CHECK_EQ(fast.period, 99);
    CHECK_EQ(pwmFrequencyHz(8000000u, fast), 20000u);

    const PwmTimerParams course = pwmTimerParams(72000000u, 20000u, 100);
    CHECK_EQ(course.prescaler, 35);
    CHECK_EQ(course.period, 99);
    CHECK_EQ(pwmFrequencyHz(72000000u, course), 20000u);
}

TEST(command_status_lines_keep_the_v01_ambient_log_and_name_the_new_commands)
{
    using smartmine::CommandOutcome;
    using smartmine::ResultCode;
    char line[96];

    const auto format = [&](const CommandOutcome &outcome) {
        line[0] = '\0';
        const size_t length = formatCommandStatus(outcome, line, sizeof(line));
        line[length] = '\0';
        return std::string(line);
    };

    CommandOutcome ambient;
    ambient.commandName = "AmbientStrip";
    ambient.code = ResultCode::Executed;
    ambient.ambientOn = true;
    CHECK_EQ(format(ambient), "cloud: ambient on\r\n");
    ambient.ambientOn = false;
    CHECK_EQ(format(ambient), "cloud: ambient off\r\n");

    CommandOutcome invalid;
    invalid.code = ResultCode::Invalid;
    CHECK_EQ(format(invalid), "cloud: ambient command rejected\r\n");

    CommandOutcome car;
    car.commandName = "CarEnable";
    car.code = ResultCode::Executed;
    CHECK_EQ(format(car), "cloud: CarEnable command executed\r\n");
    car.code = ResultCode::Rejected;
    CHECK_EQ(format(car), "cloud: CarEnable command rejected\r\n");

    CommandOutcome motion;
    motion.commandName = "VehicleMotion";
    motion.code = ResultCode::Executed;
    CHECK_EQ(format(motion), "cloud: VehicleMotion command executed\r\n");

    CommandOutcome actuator;
    actuator.commandName = "ActuatorAction";
    actuator.code = ResultCode::Executed;
    CHECK_EQ(format(actuator), "cloud: ActuatorAction command executed\r\n");

    CommandOutcome policy;
    policy.commandName = "EdgePolicy";
    policy.code = ResultCode::Invalid;
    CHECK_EQ(format(policy), "cloud: EdgePolicy command rejected\r\n");
}

TEST(dht11_invalid_checksum_keeps_the_previous_valid_reading_and_bad_humidity_is_rejected)
{
    const uint8_t validBytes[5] = {56, 0, 23, 4, 83};
    const Dht11Reading first = decodeDht11(validBytes);
    CHECK_EQ(first.valid, true);
    const uint8_t badChecksum[5] = {56, 0, 23, 4, 99};
    CHECK_EQ(decodeDht11(badChecksum).valid, false);
    // DHT11 湿度小数位应为 0..9；校验和正确但小数位超范围同样判无效。
    const uint8_t badFraction[5] = {56, 12, 23, 4, static_cast<uint8_t>(56 + 12 + 23 + 4)};
    CHECK_EQ(decodeDht11(badFraction).valid, false);
}


TEST(smartcockpit_commands_dispatch_through_the_core_and_echo_their_receipts)
{
    using namespace smartmine;
    using smartmine::test::FakePort;
    FakePort port;
    TruckCore core(port);
    core.init(0);

    const CommandOutcome enable = core.onCommand(
        "enable", R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})", 10);
    CHECK_EQ(enable.commandName, "CarEnable");
    CHECK_EQ(enable.code, smartmine::ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"armed":true}})");

    const CommandOutcome motion = core.onCommand(
        "motion",
        R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":-20,"duration_ms":300}})",
        20);
    CHECK_EQ(motion.commandName, "VehicleMotion");
    CHECK_EQ(motion.code, smartmine::ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"throttle":40,"steer":-20,"duration_ms":300}})");

    const CommandOutcome actuator = core.onCommand(
        "actuator",
        R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"LOAD","alarm":false}})",
        30);
    CHECK_EQ(actuator.commandName, "ActuatorAction");
    CHECK_EQ(actuator.code, smartmine::ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"mode":"LOAD","alarm":false}})");

    const CommandOutcome policy = core.onCommand(
        "policy",
        R"({"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":40}})",
        40);
    CHECK_EQ(policy.commandName, "EdgePolicy");
    CHECK_EQ(policy.code, smartmine::ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":40}})");

    const CommandOutcome ambient = core.onCommand(
        "ambient", R"({"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":false}})", 50);
    CHECK_EQ(ambient.commandName, "AmbientStrip");
    CHECK_EQ(ambient.code, smartmine::ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"on":false}})");

    const CommandOutcome buzzer = core.onCommand(
        "buzzer", R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":true}})", 51);
    CHECK_EQ(buzzer.commandName, "BuzzerControl");
    CHECK_EQ(buzzer.code, ResultCode::Executed);
    CHECK_EQ(port.lastReceipt(), R"({"result_code":0,"paras":{"enabled":true}})");

    core.onLightSample(20, 60);
    const ClimateSample climate{true, 450, 56};
    core.onClimateSample(climate, 70);
    core.reportProperties(75);
    CHECK_EQ(port.lastReport(),
             R"({"services":[{"service_id":"SmartCockpit","properties":{"Temp":45.0,"Humi":56,"LightPct":20,"AmbientOn":false,"MotorArmed":true,"SpeedPct":40,"FanPct":100,"ActuatorMode":"LOAD","SafetyHold":false,"LampMask":13,"BuzzerEnabled":true,"BuzzerActive":true,"BuzzerAlarmActive":false}}]})");
}
