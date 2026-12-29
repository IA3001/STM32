#pragma once

// 测试用假端口：记录核心的全部输出，供用例断言。包含本文件即可使用 TEST/CHECK。

#include "core/truck_core.hpp"
#include "test_support.hpp"

#include <ostream>
#include <string>
#include <utility>
#include <vector>

namespace smartmine {

inline std::ostream &operator<<(std::ostream &out, Direction value)
{
    switch (value) {
    case Direction::Coast:    return out << "Coast";
    case Direction::Forward:  return out << "Forward";
    case Direction::Reverse:  return out << "Reverse";
    }
    return out;
}

inline std::ostream &operator<<(std::ostream &out, AmbientMode value)
{
    switch (value) {
    case AmbientMode::Off:        return out << "Off";
    case AmbientMode::Flow:       return out << "Flow";
    case AmbientMode::HoldAllOn:  return out << "HoldAllOn";
    }
    return out;
}

inline std::ostream &operator<<(std::ostream &out, const WheelOutput &value)
{
    return out << '{' << value.direction << ' ' << static_cast<int>(value.powerPct) << "%}";
}

inline std::ostream &operator<<(std::ostream &out, const FanOutput &value)
{
    return out << '{' << value.direction << ' ' << static_cast<int>(value.powerPct) << "%}";
}

inline std::ostream &operator<<(std::ostream &out, const ActuatorOutputs &value)
{
    return out << "{left " << value.leftWheel << " right " << value.rightWheel << " fan " << value.fan
               << " lampMask " << static_cast<int>(value.lampMask) << " beeper " << value.beeperOn
               << " ambient " << value.ambient << '}';
}

inline std::ostream &operator<<(std::ostream &out, ActuatorMode value)
{
    switch (value) {
    case ActuatorMode::Idle:  return out << "IDLE";
    case ActuatorMode::Load:  return out << "LOAD";
    case ActuatorMode::Dump:  return out << "DUMP";
    case ActuatorMode::Alarm: return out << "ALARM";
    }
    return out;
}

inline std::ostream &operator<<(std::ostream &out, ResultCode value)
{
    return out << "result_code " << static_cast<int>(value);
}

namespace test {

class FakePort final : public HardwarePort {
public:
    explicit FakePort(bool motorReady = true) : motorReady_(motorReady) {}
    bool motorReady() const override { return motorReady_; }
    void applyOutputs(const ActuatorOutputs &outputs) override
    {
        outputs_ = outputs;
        ++applyCount_;
    }

    void publishCommandResult(std::string_view requestId, std::string_view receiptJson) override
    {
        receipts_.emplace_back(requestId, receiptJson);
    }

    void publishProperties(std::string_view reportJson) override
    {
        reports_.emplace_back(reportJson);
    }

    void publishVoiceFeedback(VoiceFeedbackMessage message) override
    {
        voiceMessages_.push_back(message);
    }

    void log(std::string_view line) override
    {
        lines_.emplace_back(line);
    }

    const ActuatorOutputs &outputs() const { return outputs_; }
    int applyCount() const { return applyCount_; }
    const std::vector<std::pair<std::string, std::string>> &receipts() const { return receipts_; }
    const std::vector<std::string> &reports() const { return reports_; }
    const std::vector<VoiceFeedbackMessage> &voiceMessages() const { return voiceMessages_; }
    const std::vector<std::string> &lines() const { return lines_; }

    // 最近一条命令回执的 JSON，没有回执时为空串。
    std::string lastReceipt() const { return receipts_.empty() ? std::string() : receipts_.back().second; }
    std::string lastReport() const { return reports_.empty() ? std::string() : reports_.back(); }
    std::string lastLine() const { return lines_.empty() ? std::string() : lines_.back(); }

private:
    bool motorReady_;
    ActuatorOutputs outputs_;
    int applyCount_ = 0;
    std::vector<std::pair<std::string, std::string>> receipts_;
    std::vector<std::string> reports_;
    std::vector<VoiceFeedbackMessage> voiceMessages_;
    std::vector<std::string> lines_;
};

// 把 "1ABCDE02" 和 "013C0005" 这样的契约简写变成一帧扩展数据帧。
inline CanFrame canFrame(uint32_t id, std::string_view hexData)
{
    CanFrame frame;
    frame.id = id;
    frame.extended = true;
    const size_t count = hexData.size() / 2;
    for (size_t i = 0; i < count && i < 8; ++i) {
        const char high = hexData[i * 2];
        const char low = hexData[i * 2 + 1];
        const auto digit = [](char ch) {
            return ch >= '0' && ch <= '9' ? ch - '0' : (ch | 0x20) - 'a' + 10;
        };
        frame.data[i] = static_cast<uint8_t>(digit(high) * 16 + digit(low));
    }
    frame.size = static_cast<uint8_t>(count);
    return frame;
}

}  // namespace test
}  // namespace smartmine
