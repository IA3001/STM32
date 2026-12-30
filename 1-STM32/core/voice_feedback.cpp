#include "core/voice_feedback.hpp"

namespace smartmine {

namespace {

bool isSafetyMessage(VoiceFeedbackMessage message)
{
    return message == VoiceFeedbackMessage::SafetyHoldEntered ||
           message == VoiceFeedbackMessage::SafetyHoldCleared;
}

}  // namespace

bool encodeVoiceFeedbackFrame(VoiceFeedbackMessage message, uint8_t *out, size_t capacity)
{
    if (out == nullptr || capacity < kVoiceFeedbackFrameSize) {
        return false;
    }

    out[0] = 0xAA;
    out[1] = 0x55;
    out[2] = static_cast<uint8_t>(message);
    out[3] = 0x55;
    out[4] = 0xAA;
    return true;
}

bool VoiceFeedbackQueue::enqueue(VoiceFeedbackMessage message)
{
    if (isSafetyMessage(message)) {
        head_ = 0;
        tail_ = 0;
        count_ = 0;
    } else if (count_ == kCapacity) {
        return false;
    }

    messages_[head_] = message;
    head_ = (head_ + 1) % kCapacity;
    ++count_;
    return true;
}

bool VoiceFeedbackQueue::dequeue(VoiceFeedbackMessage &message)
{
    if (count_ == 0) {
        return false;
    }

    message = messages_[tail_];
    tail_ = (tail_ + 1) % kCapacity;
    --count_;
    return true;
}

size_t VoiceFeedbackQueue::size() const
{
    return count_;
}

}  // namespace smartmine
