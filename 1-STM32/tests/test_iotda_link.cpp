#include "fake_port.hpp"
#include "iotda_link.hpp"
#include "iotda_serial.hpp"
#include "MQTTPacket.h"

#include <deque>

using namespace smartmine;

namespace {
std::deque<uint8_t> rx;
std::vector<std::string> wire;
std::string_view inflight;
uint32_t now;
bool failStart;
unsigned resets;

void receive(std::string_view bytes) { rx.insert(rx.end(), bytes.begin(), bytes.end()); }

struct Port final : HardwarePort {
    ActuatorOutputs outputs;
    bool motorReady() const override { return true; }
    void applyOutputs(const ActuatorOutputs &next) override { outputs = next; }
    void publishCommandResult(std::string_view id, std::string_view json) override { Iotda::publishCommandResult(id, json); }
    void publishProperties(std::string_view json) override { Iotda::publishProperties(json); }
    void log(std::string_view) override {}
};

void poll(TruckCore &core, uint32_t at)
{
    now = at;
    Iotda::poll(core, now);
}

void finishTx(TruckCore &core)
{
    if (!inflight.empty()) {
        // 直到完成才读取借用的缓冲，以捕捉重用、覆盖或生命周期错误。
        wire.emplace_back(inflight);
        inflight = {};
    }
    Iotda::poll(core, now);
}

void handshake(TruckCore &core, uint32_t at)
{
    poll(core, at + 100);
    poll(core, at + 1600);
    finishTx(core);
    for (unsigned i = 0; i < 7; ++i) {
        receive("OK\r\n");
        Iotda::poll(core, now);
        finishTx(core);
    }
    receive(">");
    Iotda::poll(core, now);
    finishTx(core);
    receive({"\x20\x02\x00\x00", 4});
    Iotda::poll(core, now);
    finishTx(core);
    receive({"\x90\x03\x00\x01\x01", 5});
    Iotda::poll(core, now);
    finishTx(core);
    CHECK(wire.size() >= 11);
    CHECK(!wire.empty() &&
          wire.back().find(R"("BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false)") != std::string::npos);
    CHECK(!wire.empty() && wire.back().find("/sys/properties/report") != std::string::npos);
}

void command(std::string_view id, bool armed, unsigned short packetId)
{
    std::string topicName = "$oc/devices/fixture/sys/commands/request_id=" + std::string(id);
    std::string payload = R"({"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":)";
    payload += armed ? "true}}" : "false}}";
    MQTTString topic = MQTTString_initializer;
    topic.cstring = topicName.data();
    unsigned char bytes[256];
    const int count = MQTTSerialize_publish(bytes, sizeof(bytes), 0, 1, 0, packetId, topic,
        reinterpret_cast<unsigned char *>(payload.data()), payload.size());
    CHECK(count > 0);
    receive({reinterpret_cast<char *>(bytes), static_cast<size_t>(count)});
}

constexpr std::string_view kMotion =
    R"({"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":500}})";
}  // namespace

namespace IotdaSerial {
bool init() { return true; }
void setReset(bool asserted) { resets += asserted; }
void discardRx() { rx.clear(); }
bool rxFaulted() { return false; }
bool readByte(uint8_t &byte)
{
    if (rx.empty()) {
        return false;
    }
    byte = rx.front();
    rx.pop_front();
    return true;
}

bool beginTx(const uint8_t *data, size_t size)
{
    if (failStart || !inflight.empty()) {
        return false;
    }
    inflight = {reinterpret_cast<const char *>(data), size};
    return true;
}

bool txComplete() { return inflight.empty(); }
void abortTx() { inflight = {}; }

}  // namespace IotdaSerial

TEST(serial_busy_and_puback_failure_do_not_delay_motion_expiry_or_disarm)
{
    Port port;
    TruckCore core(port);
    core.init(0);
    Iotda::start(0);
    handshake(core, 0);
    const uint32_t initialReport = now;

    command("arm", true, 7);
    poll(core, initialReport + 50);
    finishTx(core);
    finishTx(core);
    CHECK(wire[wire.size() - 2] == std::string("\x40\x02\x00\x07", 4));
    CHECK(!wire.empty() && wire.back().find("/sys/commands/response/request_id=arm") != std::string::npos);

    CHECK_EQ(core.onCommand("local-motion", kMotion, initialReport + 501).code, ResultCode::Executed);
    poll(core, initialReport + 501);
    finishTx(core);
    poll(core, initialReport + 1000);
    CHECK_EQ(now, initialReport + 1000);
    CHECK(!inflight.empty());
    CHECK_EQ(port.outputs.leftWheel, (WheelOutput{Direction::Forward, 40}));
    core.tick(initialReport + 1001);
    CHECK_EQ(port.outputs.leftWheel, WheelOutput{});
    CHECK(!inflight.empty());
    finishTx(core);

    CHECK_EQ(core.onCommand("local-motion-2", kMotion, initialReport + 1010).code, ResultCode::Executed);
    poll(core, initialReport + 1010);
    finishTx(core);
    failStart = true;
    command("stop", false, 8);
    poll(core, initialReport + 1011);
    CHECK_EQ(now, initialReport + 1011);
    CHECK_EQ(port.outputs.leftWheel, WheelOutput{});
    CHECK_EQ(port.outputs.rightWheel, WheelOutput{});
    CHECK_EQ(port.outputs.lampMask, 2);
    CHECK(inflight.empty());
    CHECK(!wire.empty());
    CHECK_EQ(resets, 1u);
    failStart = false;
    poll(core, initialReport + 6011);
    handshake(core, initialReport + 6011);
    CHECK(!wire.empty() && wire.back().find(R"("MotorArmed":false,"SpeedPct":0)") != std::string::npos);
    const uint32_t reconnected = now;

    // Another command arrives while the report owns the serial port. Both receipts must
    // survive reuse of the core JSON buffer and appear after their own PUBACKs.
    poll(core, reconnected + 1000);
    command("arm-again", true, 9);
    command("stop-again", false, 10);
    poll(core, reconnected + 1001);
    poll(core, reconnected + 1002);
    CHECK_EQ(port.outputs.lampMask, 18);
    const auto beforeDrain = wire.size();
    for (unsigned i = 0; i < 5; ++i) {
        finishTx(core);
    }
    CHECK_EQ(wire.size(), beforeDrain + 5);
    if (wire.size() == beforeDrain + 5) {
        CHECK(wire[beforeDrain].find("/sys/properties/report") != std::string::npos);
        CHECK(wire[beforeDrain + 1] == std::string("\x40\x02\x00\x09", 4));
        CHECK(wire[beforeDrain + 2].find(R"(request_id=arm-again)") != std::string::npos);
        CHECK(wire[beforeDrain + 2].find(R"("armed":true)") != std::string::npos);
        CHECK(wire[beforeDrain + 3] == std::string("\x40\x02\x00\x0a", 4));
        CHECK(wire[beforeDrain + 4].find(R"(request_id=stop-again)") != std::string::npos);
        CHECK(wire[beforeDrain + 4].find(R"("armed":false)") != std::string::npos);
    }

    poll(core, reconnected + 15000);
    finishTx(core);
    receive({"\xd0\x00", 2});
    poll(core, reconnected + 15001);
    finishTx(core);
    CHECK(wire[wire.size() - 2] == std::string("\xc0\x00", 2));
    CHECK(!wire.empty() && wire.back().find("/sys/properties/report") != std::string::npos);

    // On timeout, apply a received stop before aborting the packet and clearing the queue.
    command("arm-for-timeout", true, 11);
    poll(core, reconnected + 15010);
    finishTx(core);
    finishTx(core);
    CHECK_EQ(core.onCommand("motion-timeout", kMotion, reconnected + 15999).code, ResultCode::Executed);
    poll(core, reconnected + 15999);
    finishTx(core);
    poll(core, reconnected + 16000);
    CHECK(!inflight.empty());
    command("stop-at-timeout", false, 12);
    poll(core, reconnected + 16110);
    CHECK(std::string_view(Iotda::status()).find("transmit timed out") != std::string_view::npos);
    CHECK_EQ(port.outputs.leftWheel, WheelOutput{});
    CHECK_EQ(port.outputs.lampMask, 2);
    CHECK(inflight.empty());

    poll(core, reconnected + 21110);
    handshake(core, reconnected + 21110);
    const uint32_t again = now;
    poll(core, again + 1000); // Hold the report while commands fill the FIFO.
    unsigned short packetId = 20;
    for (unsigned i = 0; i < 3; ++i) {
        command("queued-arm", true, packetId++);
        poll(core, again + 1001 + i);
    }
    CHECK_EQ(port.outputs.lampMask, 16);
    command("queue-full-stop", false, packetId);
    poll(core, again + 1004);
    CHECK(std::string_view(Iotda::status()).find("TX queue full") != std::string_view::npos);
    CHECK_EQ(port.outputs.lampMask, 2);
    CHECK(inflight.empty());
    const auto beforeReconnect = wire.size();
    poll(core, again + 6004);
    handshake(core, again + 6004);
    CHECK_EQ(wire.size(), beforeReconnect + 11);
    CHECK(!wire.empty() && wire.back().find(R"("MotorArmed":false,"SpeedPct":0)") != std::string::npos);

    const uint32_t lastSession = now;
    poll(core, lastSession + 15000);
    finishTx(core);
    finishTx(core);
    poll(core, lastSession + 22000);
    CHECK(std::string_view(Iotda::status()).find("keepalive timed out") != std::string_view::npos);
    CHECK_EQ(port.outputs.lampMask, 2);
}
