#pragma once

#include <cstddef>
#include <cstdint>

namespace smartmine {

// SU-03T uart_in message numbers from the checked-in platform configuration.
enum class VoiceFeedbackMessage : uint8_t {
    MotorLocked = 1,
    MotorUnlocked = 2,
    AmbientEnabled = 3,
    AmbientDisabled = 4,
    LoadingStarted = 5,
    DumpingStarted = 6,
    ActuatorStopped = 7,
    EdgePolicyUpdated = 8,
    BuzzerEnabled = 9,
    BuzzerDisabled = 10,
    DriveControlApplied = 11,
    CommandRejected = 12,
    SafetyHoldEntered = 13,
    SafetyHoldCleared = 14,
};

constexpr size_t kVoiceFeedbackFrameSize = 5;

// SU-03T UART message with no parameters: AA 55 message-number 55 AA.
bool encodeVoiceFeedbackFrame(VoiceFeedbackMessage message, uint8_t *out, size_t capacity);

class VoiceFeedbackQueue {
public:
    static constexpr size_t kCapacity = 8;

    // Safety state changes replace pending ordinary speech. The currently
    // transmitting frame is kept intact by the UART adapter.
    bool enqueue(VoiceFeedbackMessage message);
    bool dequeue(VoiceFeedbackMessage &message);
    size_t size() const;

private:
    VoiceFeedbackMessage messages_[kCapacity]{};
    size_t head_ = 0;
    size_t tail_ = 0;
    size_t count_ = 0;
};

}  // namespace smartmine
