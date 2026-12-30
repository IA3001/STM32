#include "core/voice_feedback.hpp"
#include "fake_port.hpp"

#include <array>

using namespace smartmine;
using namespace smartmine::test;

TEST(su03t_frame_uses_platform_message_number_and_delimiters)
{
    std::array<uint8_t, kVoiceFeedbackFrameSize> frame{};
    CHECK(encodeVoiceFeedbackFrame(VoiceFeedbackMessage::SafetyHoldEntered, frame.data(), frame.size()));
    CHECK_EQ(frame[0], 0xAA);
    CHECK_EQ(frame[1], 0x55);
    CHECK_EQ(frame[2], 13);
    CHECK_EQ(frame[3], 0x55);
    CHECK_EQ(frame[4], 0xAA);
}

TEST(su03t_message_numbers_match_the_platform_configuration_order)
{
    constexpr std::array<VoiceFeedbackMessage, 14> messages = {
        VoiceFeedbackMessage::MotorLocked,
        VoiceFeedbackMessage::MotorUnlocked,
        VoiceFeedbackMessage::AmbientEnabled,
        VoiceFeedbackMessage::AmbientDisabled,
        VoiceFeedbackMessage::LoadingStarted,
        VoiceFeedbackMessage::DumpingStarted,
        VoiceFeedbackMessage::ActuatorStopped,
        VoiceFeedbackMessage::EdgePolicyUpdated,
        VoiceFeedbackMessage::BuzzerEnabled,
        VoiceFeedbackMessage::BuzzerDisabled,
        VoiceFeedbackMessage::DriveControlApplied,
        VoiceFeedbackMessage::CommandRejected,
        VoiceFeedbackMessage::SafetyHoldEntered,
        VoiceFeedbackMessage::SafetyHoldCleared,
    };

    for (size_t i = 0; i < messages.size(); ++i) {
        std::array<uint8_t, kVoiceFeedbackFrameSize> frame{};
        CHECK(encodeVoiceFeedbackFrame(messages[i], frame.data(), frame.size()));
        CHECK_EQ(frame[2], static_cast<uint8_t>(i + 1));
    }
}

TEST(su03t_frame_rejects_missing_output_space)
{
    std::array<uint8_t, kVoiceFeedbackFrameSize - 1> frame{};
    CHECK(!encodeVoiceFeedbackFrame(VoiceFeedbackMessage::MotorLocked, frame.data(), frame.size()));
    CHECK(!encodeVoiceFeedbackFrame(VoiceFeedbackMessage::MotorLocked, nullptr, frame.size()));
}

TEST(safety_feedback_replaces_queued_ordinary_messages)
{
    VoiceFeedbackQueue queue;
    CHECK(queue.enqueue(VoiceFeedbackMessage::MotorLocked));
    CHECK(queue.enqueue(VoiceFeedbackMessage::BuzzerEnabled));
    CHECK(queue.enqueue(VoiceFeedbackMessage::SafetyHoldEntered));
    CHECK_EQ(queue.size(), 1u);

    VoiceFeedbackMessage message{};
    CHECK(queue.dequeue(message));
    CHECK_EQ(static_cast<uint8_t>(message), static_cast<uint8_t>(VoiceFeedbackMessage::SafetyHoldEntered));
    CHECK(!queue.dequeue(message));
}

TEST(ordinary_feedback_queue_is_bounded)
{
    VoiceFeedbackQueue queue;
    for (size_t i = 0; i < VoiceFeedbackQueue::kCapacity; ++i) {
        CHECK(queue.enqueue(VoiceFeedbackMessage::MotorLocked));
    }
    CHECK(!queue.enqueue(VoiceFeedbackMessage::MotorUnlocked));
}

TEST(core_reports_command_results_and_safety_changes_once_per_request)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    const char lock[] = R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":false}})";
    CHECK_EQ(core.onCommand("voice-lock-1", lock, 10).code, ResultCode::Executed);
    CHECK_EQ(port.voiceMessages().size(), 1u);
    CHECK_EQ(static_cast<uint8_t>(port.voiceMessages().back()),
             static_cast<uint8_t>(VoiceFeedbackMessage::MotorLocked));

    CHECK_EQ(core.onCommand("voice-lock-1", lock, 20).code, ResultCode::Executed);
    CHECK_EQ(port.voiceMessages().size(), 1u);

    const char alarm[] = R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true}})";
    CHECK_EQ(core.onCommand("voice-alarm-1", alarm, 30).code, ResultCode::Executed);
    CHECK_EQ(static_cast<uint8_t>(port.voiceMessages().back()),
             static_cast<uint8_t>(VoiceFeedbackMessage::SafetyHoldEntered));

    const char clear[] = R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"IDLE","alarm":false}})";
    CHECK_EQ(core.onCommand("voice-clear-1", clear, 40).code, ResultCode::Executed);
    CHECK_EQ(static_cast<uint8_t>(port.voiceMessages().back()),
             static_cast<uint8_t>(VoiceFeedbackMessage::SafetyHoldCleared));
}

TEST(core_reports_safety_hold_rejection_without_claiming_success)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    const char alarm[] = R"({"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true}})";
    core.onCommand("voice-alarm-2", alarm, 10);
    const char unlock[] = R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})";
    CHECK_EQ(core.onCommand("voice-unlock-2", unlock, 20).code, ResultCode::Rejected);
    CHECK_EQ(static_cast<uint8_t>(port.voiceMessages().back()),
             static_cast<uint8_t>(VoiceFeedbackMessage::CommandRejected));
}

TEST(core_reports_non_motion_command_categories)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);

    const char ambientOn[] = R"({"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":true}})";
    const char ambientOff[] = R"({"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":false}})";
    const char buzzerOn[] = R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":true}})";
    const char buzzerOff[] = R"({"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":false}})";

    CHECK_EQ(core.onCommand("voice-ambient-on", ambientOn, 10).code, ResultCode::Executed);
    CHECK_EQ(static_cast<uint8_t>(port.voiceMessages().back()),
             static_cast<uint8_t>(VoiceFeedbackMessage::AmbientEnabled));
    CHECK_EQ(core.onCommand("voice-ambient-off", ambientOff, 20).code, ResultCode::Executed);
    CHECK_EQ(static_cast<uint8_t>(port.voiceMessages().back()),
             static_cast<uint8_t>(VoiceFeedbackMessage::AmbientDisabled));
    CHECK_EQ(core.onCommand("voice-buzzer-on", buzzerOn, 30).code, ResultCode::Executed);
    CHECK_EQ(static_cast<uint8_t>(port.voiceMessages().back()),
             static_cast<uint8_t>(VoiceFeedbackMessage::BuzzerEnabled));
    CHECK_EQ(core.onCommand("voice-buzzer-off", buzzerOff, 40).code, ResultCode::Executed);
    CHECK_EQ(static_cast<uint8_t>(port.voiceMessages().back()),
             static_cast<uint8_t>(VoiceFeedbackMessage::BuzzerDisabled));
}

TEST(accepted_motion_keepalive_is_not_spoken)
{
    FakePort port;
    TruckCore core(port);
    core.init(0);
    const char unlock[] = R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}})";
    const char motion[] = R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":10,"steer":0,"duration_ms":300}})";
    CHECK_EQ(core.onCommand("voice-motion-unlock", unlock, 10).code, ResultCode::Executed);
    const size_t beforeMotion = port.voiceMessages().size();
    CHECK_EQ(core.onCommand("voice-motion-pulse", motion, 20).code, ResultCode::Executed);
    CHECK_EQ(port.voiceMessages().size(), beforeMotion);
}
