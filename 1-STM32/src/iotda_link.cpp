#include "iotda_link.hpp"

#include "core/truck_core.hpp"
#include "device_logic.hpp"
#include "iotda_serial.hpp"
#include "MQTTPacket.h"

#ifdef MINING_TRUCK_DEPLOYMENT_CONFIG
#include MINING_TRUCK_DEPLOYMENT_CONFIG
#else
#include "deployment_config.example.h"
#endif

#include <cstdio>
#include <cstring>
#include <string_view>

namespace {

enum class Stage {
    Inactive, Retry, Reset, Boot, Probe, EchoOff, Station, Single, Join,
    TlsAuth, TlsIdentity, TlsSni, Socket, Transparent, Prompt, ConnAck, SubAck, Online,
};

constexpr unsigned kTxDepth = 8;
constexpr unsigned kTxTimeoutMs = 110;
constexpr unsigned kPropertyIntervalMs = 1000;
constexpr unsigned kKeepAliveSeconds = 30;
constexpr unsigned kPingIntervalMs = 15000;
constexpr unsigned kPingTimeoutMs = 7000;
constexpr uint16_t kSubscriptionId = 1;
constexpr char kSubscription[] = "$oc/devices/" DEPLOY_IOTDA_DEVICE_ID "/sys/commands/#";
constexpr std::string_view kRequestPrefix = "$oc/devices/" DEPLOY_IOTDA_DEVICE_ID "/sys/commands/request_id=";
constexpr char kResponsePrefix[] = "$oc/devices/" DEPLOY_IOTDA_DEVICE_ID "/sys/commands/response/request_id=";
constexpr char kPropertiesTopic[] = "$oc/devices/" DEPLOY_IOTDA_DEVICE_ID "/sys/properties/report";
constexpr size_t kRequestIdLimit = 64;

static_assert(DEPLOY_MQTT_PORT > 0 && DEPLOY_MQTT_PORT <= 65535);
static_assert(sizeof(DEPLOY_WIFI_SSID) <= 33 && sizeof(DEPLOY_WIFI_PASSWORD) <= 65);
static_assert(sizeof(DEPLOY_MQTT_HOST) <= 128 && sizeof(DEPLOY_IOTDA_DEVICE_ID) <= 129);
static_assert(sizeof(DEPLOY_MQTT_CLIENT_ID) <= 257 && sizeof(DEPLOY_MQTT_PASSWORD) <= 257);

unsigned char received[1024];
unsigned char outgoing[1024];
struct TxPacket {
    size_t size;
    uint8_t data[sizeof(outgoing)];
};
TxPacket txQueue[kTxDepth];
unsigned txHead = 0;
unsigned txCount = 0;  // 包含仍由 USART3 中断持有的队首。
bool txActive = false;
const char *txFault = nullptr;
uint32_t txDeadline = 0;
char atLine[96];
size_t atLineSize = 0;
bool discardLine = false;
char joinCommand[224];
char socketCommand[160];
#ifdef SMARTMINE_MANAGED_DRIVE
char tlsIdentityCommand[96];
char tlsSniCommand[96];
#endif

Stage stage = Stage::Inactive;
const char *linkStatus = "cloud: not configured\r\n";
char commandStatus[2][96];
uint8_t commandStatusIndex = 0;
uint32_t deadline = 0;
uint32_t lastPing = 0;
uint32_t lastReport = 0;
bool pingPending = false;
bool skipPromptPadding = false;
MQTTTransport stream{};

void advance(Stage next, uint32_t now, uint32_t timeout)
{
    stage = next;
    deadline = now + timeout;
}

bool expired(uint32_t now, uint32_t at)
{
    return static_cast<int32_t>(now - at) >= 0;
}

void retry(uint32_t now, const char *message)
{
    IotdaSerial::abortTx();
    IotdaSerial::setReset(true);
    txHead = txCount = 0;
    txActive = false;
    txFault = nullptr;
    stream = {};
    pingPending = false;
    linkStatus = message;
    advance(Stage::Retry, now, 5000);
}

bool enqueue(const uint8_t *bytes, size_t size)
{
    if (txFault) {
        return false;
    }
    if (size == 0 || size > sizeof(outgoing) || txCount == kTxDepth) {
        txFault = "cloud: serial packet invalid or TX queue full\r\n";
        return false;
    }
    auto &packet = txQueue[(txHead + txCount) % kTxDepth];
    packet.size = size;
    std::memcpy(packet.data, bytes, size);
    ++txCount;
    return true;
}

void reapTx(uint32_t now)
{
    if (txActive && IotdaSerial::txComplete()) {
        txActive = false;
        txHead = (txHead + 1) % kTxDepth;
        --txCount;
    } else if (txActive && expired(now, txDeadline)) {
        txFault = "cloud: ESP8266 UART transmit timed out\r\n";
    }
}

void startTx(uint32_t now)
{
    if (txFault == nullptr && !txActive && txCount != 0) {
        const auto &packet = txQueue[txHead];
        if (IotdaSerial::beginTx(packet.data, packet.size)) {
            txActive = true;
            txDeadline = now + kTxTimeoutMs;
        } else {
            txFault = "cloud: ESP8266 UART transmit start failed\r\n";
        }
    }
    if (txFault) {
        retry(now, txFault);
    }
}

void sendAt(Stage next, const char *command, uint32_t now, uint32_t timeout)
{
    atLineSize = 0;
    discardLine = false;
    if (enqueue(reinterpret_cast<const uint8_t *>(command), std::strlen(command))) {
        advance(next, now, timeout);
    }
}

bool sendMqtt(int length)
{
    return enqueue(outgoing, length > 0 ? static_cast<size_t>(length) : 0);
}

int readMqtt(void *, unsigned char *buffer, int length)
{
    int read = 0;
    uint8_t byte;
    for (int consumed = 0; read < length && consumed < length + 16 && IotdaSerial::readByte(byte); ++consumed) {
        // MQTT CONNACK 以 0x20 开头，因此提示符后只跳过换行字符。
        if (skipPromptPadding && (byte == '\r' || byte == '\n')) {
            continue;
        }
        skipPromptPadding = false;
        buffer[read++] = byte;
    }
    if (stream.state == 0 && read != 0) {
        const int type = buffer[0] >> 4;
        if (type != CONNACK && type != SUBACK && type != PUBLISH && type != PINGRESP) {
            return -1;
        }
    }
    return read;
}

void connectMqtt(uint32_t now)
{
    stream = {};
    stream.getfn = readMqtt;
    skipPromptPadding = true;
    MQTTPacket_connectData options = MQTTPacket_connectData_initializer;
    options.MQTTVersion = 4;
    options.clientID.cstring = const_cast<char *>(DEPLOY_MQTT_CLIENT_ID);
    options.username.cstring = const_cast<char *>(DEPLOY_IOTDA_DEVICE_ID);
    options.password.cstring = const_cast<char *>(DEPLOY_MQTT_PASSWORD);
    options.cleansession = 1;
    options.keepAliveInterval = kKeepAliveSeconds;
    if (sendMqtt(MQTTSerialize_connect(outgoing, sizeof(outgoing), &options))) {
        advance(Stage::ConnAck, now, 8000);
    }
}

void subscribe(uint32_t now)
{
    MQTTString topic = MQTTString_initializer;
    topic.cstring = const_cast<char *>(kSubscription);
    int qos = 1;
    if (sendMqtt(MQTTSerialize_subscribe(outgoing, sizeof(outgoing), 0, kSubscriptionId, 1, &topic, &qos))) {
        advance(Stage::SubAck, now, 8000);
    }
}

bool validRequestId(std::string_view id)
{
    return !id.empty() && id.size() <= kRequestIdLimit &&
           id.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-") ==
               std::string_view::npos;
}

void publish(MQTTString topic, std::string_view json)
{
    const int length = MQTTSerialize_publish(outgoing, sizeof(outgoing), 0, 0, 0, 0, topic,
        reinterpret_cast<unsigned char *>(const_cast<char *>(json.data())), json.size());
    sendMqtt(length);
}

void receiveCommand(smartmine::TruckCore &core, uint32_t now)
{
    // 将报文交给解码器前，先检查可变报头的范围。
    size_t headerLength = 2;
    while ((received[headerLength - 1] & 0x80) != 0) {
        ++headerLength;
    }
    const size_t packetLength = stream.len;
    const int qosBits = (received[0] >> 1) & 3;
    if (qosBits > 1 || packetLength < headerLength + 2) {
        retry(now, "cloud: invalid MQTT publish header\r\n");
        return;
    }
    const size_t topicLength = (received[headerLength] << 8) | received[headerLength + 1];
    if (topicLength == 0 || topicLength + headerLength + 2 + 2 * qosBits > packetLength) {
        retry(now, "cloud: invalid MQTT publish topic\r\n");
        return;
    }

    unsigned char duplicate, retained, *payload;
    unsigned short packetId;
    int qos, payloadLength;
    MQTTString topic = MQTTString_initializer;
    if (MQTTDeserialize_publish(&duplicate, &qos, &retained, &packetId, &topic, &payload, &payloadLength,
                                received, packetLength) != 1) {
        retry(now, "cloud: invalid MQTT publish\r\n");
        return;
    }
    if (qos == 1) {
        // 先排队传输确认，再生成同一条命令的业务回执。排队失败也须执行本地命令。
        sendMqtt(MQTTSerialize_puback(outgoing, sizeof(outgoing), packetId));
    }
    std::string_view name(topic.lenstring.data, topic.lenstring.len);
    if (retained || name.size() <= kRequestPrefix.size() ||
        name.compare(0, kRequestPrefix.size(), kRequestPrefix) != 0) {
        return;
    }
    name.remove_prefix(kRequestPrefix.size());
    if (!validRequestId(name)) {
        return;
    }
    const auto result = core.onCommand(name,
        {reinterpret_cast<const char *>(payload), static_cast<size_t>(payloadLength)}, now);
    if (txFault) {
        return;  // poll() 将记录链路故障并复位发送队列。
    }
    const size_t statusLength =
        device::formatCommandStatus(result, commandStatus[commandStatusIndex], sizeof(commandStatus[0]));
    if (statusLength != 0) {
        linkStatus = commandStatus[commandStatusIndex];
        commandStatusIndex ^= 1u;  // 双缓冲让主循环的指针比较能区分连续两条回执
    }
}

void pollMqtt(smartmine::TruckCore &core, uint32_t now)
{
    const int packet = MQTTPacket_readnb(received, sizeof(received), &stream);
    if (packet < 0) {
        retry(now, "cloud: MQTT stream closed or invalid\r\n");
    } else if (stage == Stage::ConnAck && packet == CONNACK) {
        unsigned char session, code;
        if (stream.len == 4 && MQTTDeserialize_connack(&session, &code, received, stream.len) == 1 && code == 0) {
            subscribe(now);
        } else {
            retry(now, "cloud: MQTT CONNECT rejected\r\n");
        }
    } else if (stage == Stage::SubAck && packet == SUBACK) {
        unsigned short id;
        int count, qos;
        if (stream.len == 5 && MQTTDeserialize_suback(&id, 1, &count, &qos, received, stream.len) == 1 &&
            id == kSubscriptionId && count == 1 && (qos == 0 || qos == 1)) {
            stage = Stage::Online;
            lastPing = now;
            pingPending = false;
            linkStatus = "cloud: IoTDA online, subscribed\r\n";
            core.setCloudSubscribed(true, now);
            lastReport = now - kPropertyIntervalMs;  // 本轮可发送首份快照。
        } else {
            retry(now, "cloud: MQTT subscription rejected\r\n");
        }
    } else if (stage == Stage::Online && packet == PUBLISH) {
        receiveCommand(core, now);
    } else if (stage == Stage::Online && packet == PINGRESP && stream.len == 2) {
        pingPending = false;
    }
    if ((stage == Stage::ConnAck || stage == Stage::SubAck) && expired(now, deadline)) {
        retry(now, "cloud: MQTT handshake timed out\r\n");
    } else if (stage == Stage::Online) {
        if (pingPending && expired(now, deadline)) {
            retry(now, "cloud: MQTT keepalive timed out\r\n");
        } else if (!pingPending && txCount < kTxDepth && now - lastPing >= kPingIntervalMs &&
                   sendMqtt(MQTTSerialize_pingreq(outgoing, sizeof(outgoing)))) {
            pingPending = true;
            lastPing = now;
            deadline = now + kPingTimeoutMs;
        }
    }
}

void handleAtLine(std::string_view line, uint32_t now)
{
    if (line == "ERROR" || line == "FAIL" || line == "CLOSED" || line.substr(0, 4) == "busy") {
        const char *message = "cloud: ESP8266 command failed\r\n";
        if (stage == Stage::Join) {
            message = "cloud: Wi-Fi join failed\r\n";
        } else if (stage == Stage::TlsAuth) {
            message = "cloud: ESP-AT rejected CIPSSLCCONF\r\n";
        } else if (stage == Stage::TlsIdentity) {
            message = "cloud: ESP-AT rejected CIPSSLCCN\r\n";
        } else if (stage == Stage::TlsSni) {
            message = "cloud: ESP-AT rejected CIPSSLCSNI\r\n";
        } else if (stage == Stage::Socket) {
            message = "cloud: MQTT connection failed\r\n";
        }
        retry(now, message);
        return;
    }
    if (line != "OK") {
        return;
    }
    switch (stage) {
    case Stage::Probe:       sendAt(Stage::EchoOff, "ATE0\r\n", now, 1000); break;
    case Stage::EchoOff:     sendAt(Stage::Station, "AT+CWMODE=1\r\n", now, 3000); break;
    case Stage::Station:     sendAt(Stage::Single, "AT+CIPMUX=0\r\n", now, 2000); break;
    case Stage::Single:      sendAt(Stage::Join, joinCommand, now, 20000); break;
    case Stage::Join:
        linkStatus = "cloud: Wi-Fi connected\r\n";
#ifdef SMARTMINE_MANAGED_DRIVE
        sendAt(Stage::TlsAuth, "AT+CIPSSLCCONF=2,0,0\r\n", now, 2000);
#else
        sendAt(Stage::Socket, socketCommand, now, 15000);
#endif
        break;
#ifdef SMARTMINE_MANAGED_DRIVE
    case Stage::TlsAuth: sendAt(Stage::TlsIdentity, tlsIdentityCommand, now, 2000); break;
    case Stage::TlsIdentity: sendAt(Stage::TlsSni, tlsSniCommand, now, 2000); break;
    case Stage::TlsSni: sendAt(Stage::Socket, socketCommand, now, 15000); break;
#endif
    case Stage::Socket:      sendAt(Stage::Transparent, "AT+CIPMODE=1\r\n", now, 2000); break;
    case Stage::Transparent: sendAt(Stage::Prompt, "AT+CIPSEND\r\n", now, 3000); break;
    default: break;
    }
}

void pollAt(uint32_t now)
{
    uint8_t byte;
    for (unsigned n = 0; n < 128 && IotdaSerial::readByte(byte); ++n) {
        if (stage == Stage::Prompt && byte == '>') {
            connectMqtt(now);
            return;
        }
        if (byte == '\n') {
            if (!discardLine && atLineSize != 0) {
                const Stage previous = stage;
                handleAtLine({atLine, atLineSize}, now);
                if (stage != previous) {
                    return;
                }
            }
            atLineSize = 0;
            discardLine = false;
        } else if (byte != '\r' && !discardLine) {
            if (atLineSize == sizeof(atLine)) {
                discardLine = true;
            } else {
                atLine[atLineSize++] = static_cast<char>(byte);
            }
        }
    }
    if (expired(now, deadline)) {
        const char *message = "cloud: ESP8266 AT response timed out\r\n";
        if (stage == Stage::Join) {
            message = "cloud: Wi-Fi join timed out\r\n";
        } else if (stage == Stage::Socket) {
            message = "cloud: MQTT connection timed out\r\n";
        }
        retry(now, message);
    }
}

char *appendAtArgument(char *out, std::string_view value)
{
    for (char ch : value) {
        if (ch == '"' || ch == '\\' || ch == ',') {
            *out++ = '\\';
        }
        *out++ = ch;
    }
    return out;
}

}  // 匿名命名空间

namespace Iotda {

void start(uint32_t now)
{
    if (sizeof(DEPLOY_WIFI_SSID) == 1 || sizeof(DEPLOY_MQTT_HOST) == 1 ||
        sizeof(DEPLOY_IOTDA_DEVICE_ID) == 1 || sizeof(DEPLOY_MQTT_CLIENT_ID) == 1 ||
        sizeof(DEPLOY_MQTT_PASSWORD) == 1) {
        return;
    }
    if (std::strpbrk(DEPLOY_WIFI_SSID, "\r\n") || std::strpbrk(DEPLOY_WIFI_PASSWORD, "\r\n") ||
        std::strspn(DEPLOY_MQTT_HOST, "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-") !=
            sizeof(DEPLOY_MQTT_HOST) - 1 ||
        std::strpbrk(DEPLOY_IOTDA_DEVICE_ID, "/+#\r\n")) {
        linkStatus = "cloud: invalid local configuration\r\n";
        return;
    }
    std::strcpy(joinCommand, "AT+CWJAP=\"");
    char *out = appendAtArgument(joinCommand + std::strlen(joinCommand), DEPLOY_WIFI_SSID);
    std::memcpy(out, "\",\"", 3);
    out = appendAtArgument(out + 3, DEPLOY_WIFI_PASSWORD);
    std::strcpy(out, "\"\r\n");
#ifdef SMARTMINE_MANAGED_DRIVE
    if (sizeof(DEPLOY_MQTT_HOST) > 65) {
        linkStatus = "cloud: managed driving requires a TLS hostname and port\r\n";
        return;
    }
    std::snprintf(tlsIdentityCommand, sizeof(tlsIdentityCommand), "AT+CIPSSLCCN=\"%s\"\r\n", DEPLOY_MQTT_HOST);
    std::snprintf(tlsSniCommand, sizeof(tlsSniCommand), "AT+CIPSSLCSNI=\"%s\"\r\n", DEPLOY_MQTT_HOST);
    constexpr const char *protocol = "SSL";
    // Ordinary bench firmware defaults to plaintext MQTT on 1883. A managed
    // build must stay on IoTDA's TLS endpoint even when the local header was
    // copied without changing that default.
    constexpr uint16_t mqttPort = DEPLOY_MQTT_PORT == 1883 ? 8883 : DEPLOY_MQTT_PORT;
#else
    constexpr const char *protocol = "TCP";
    constexpr uint16_t mqttPort = DEPLOY_MQTT_PORT;
#endif
    std::snprintf(socketCommand, sizeof(socketCommand), "AT+CIPSTART=\"%s\",\"%s\",%u\r\n",
                  protocol, DEPLOY_MQTT_HOST, static_cast<unsigned>(mqttPort));

    if (!IotdaSerial::init()) {
        linkStatus = "cloud: ESP8266 UART init failed\r\n";
        return;
    }
    linkStatus = "cloud: starting ESP8266\r\n";
    advance(Stage::Reset, now, 100);
}

void poll(smartmine::TruckCore &core, uint32_t now)
{
    if (stage == Stage::Inactive) {
        return;
    }
    if (stage == Stage::Retry || stage == Stage::Reset || stage == Stage::Boot) {
        if (!expired(now, deadline)) {
            return;
        }
        if (stage == Stage::Retry) {
            linkStatus = "cloud: restarting ESP8266\r\n";
            advance(Stage::Reset, now, 100);
        } else if (stage == Stage::Reset) {
            IotdaSerial::setReset(false);
            advance(Stage::Boot, now, 1500);
        } else {
            IotdaSerial::discardRx();
            sendAt(Stage::Probe, "AT\r\n", now, 1500);
            startTx(now);
        }
        return;
    }
    reapTx(now);
    if (IotdaSerial::rxFaulted()) {
        retry(now, "cloud: ESP8266 UART receive error\r\n");
    } else if (stage == Stage::ConnAck || stage == Stage::SubAck || stage == Stage::Online) {
        pollMqtt(core, now);
    } else {
        pollAt(now);
    }
    if (stage == Stage::Online && !txFault && txCount == 0 && now - lastReport >= kPropertyIntervalMs) {
        lastReport = now;
        core.reportProperties(now);
    }
    startTx(now);
    if (stage == Stage::Retry) {
        core.setCloudSubscribed(false, now);
    }
}

void publishCommandResult(std::string_view requestId, std::string_view json)
{
    if (stage != Stage::Online || !validRequestId(requestId)) {
        return;
    }
    char topicName[sizeof(kResponsePrefix) + kRequestIdLimit];
    std::snprintf(topicName, sizeof(topicName), "%s%.*s", kResponsePrefix,
                  static_cast<int>(requestId.size()), requestId.data());
    MQTTString topic = MQTTString_initializer;
    topic.cstring = topicName;
    publish(topic, json);
}

void publishProperties(std::string_view json)
{
    if (stage == Stage::Online && txCount == 0) {
        MQTTString topic = MQTTString_initializer;
        topic.cstring = const_cast<char *>(kPropertiesTopic);
        publish(topic, json);
    }
}

const char *status()
{
    return linkStatus;
}

}  // Iotda 命名空间
