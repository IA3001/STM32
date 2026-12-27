#pragma once

#include <cstddef>
#include <cstdint>

namespace IotdaSerial {

bool init();
void setReset(bool asserted);
void discardRx();
bool rxFaulted();
bool readByte(uint8_t &byte);

// 调用者持有缓存，直到 txComplete() 或 abortTx()。
bool beginTx(const uint8_t *bytes, size_t size);
bool txComplete();
void abortTx();

}  // namespace IotdaSerial
