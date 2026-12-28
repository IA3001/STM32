#include "can_bus.hpp"

#include "stm32f1xx_hal.h"

namespace {

constexpr uint32_t kLoopbackTimeoutMs = 20;
CAN_HandleTypeDef can{};
uint32_t canErrors = 0;
uint32_t canLastError = 0;

void recordReceiveFailure()
{
    ++canErrors;
    canLastError = HAL_CAN_GetError(&can);
}

bool startInMode(uint32_t mode)
{
    can.Instance = CAN1;
    can.Init.Mode = mode;
    // PCLK1 为 8 MHz。每位包含同步段 1 个时间量子、时间段 1 的 13 个及时间段 2 的 2 个。
    can.Init.Prescaler = 1;
    can.Init.SyncJumpWidth = CAN_SJW_1TQ;
    can.Init.TimeSeg1 = CAN_BS1_13TQ;
    can.Init.TimeSeg2 = CAN_BS2_2TQ;

    CAN_FilterTypeDef filter{};
    filter.FilterMode = CAN_FILTERMODE_IDMASK;
    filter.FilterScale = CAN_FILTERSCALE_32BIT;
    filter.FilterFIFOAssignment = CAN_RX_FIFO0;
    filter.FilterActivation = ENABLE;

    return HAL_CAN_Init(&can) == HAL_OK &&
           HAL_CAN_ConfigFilter(&can, &filter) == HAL_OK &&
           HAL_CAN_Start(&can) == HAL_OK;
}

bool checkLoopback()
{
    if (!startInMode(CAN_MODE_SILENT_LOOPBACK)) {
        return false;
    }

    CAN_TxHeaderTypeDef tx{};
    tx.StdId = 0x123;
    tx.IDE = CAN_ID_STD;
    tx.RTR = CAN_RTR_DATA;
    tx.DLC = 2;
    uint8_t sent[8] = {0xA5, 0x5A};
    uint32_t mailbox;
    if (HAL_CAN_AddTxMessage(&can, &tx, sent, &mailbox) != HAL_OK) {
        return false;
    }

    const uint32_t startedAt = HAL_GetTick();
    while (HAL_CAN_GetRxFifoFillLevel(&can, CAN_RX_FIFO0) == 0) {
        if (HAL_GetTick() - startedAt >= kLoopbackTimeoutMs) {
            return false;
        }
    }

    CAN_RxHeaderTypeDef rx{};
    uint8_t received[8];
    return HAL_CAN_GetRxMessage(&can, CAN_RX_FIFO0, &rx, received) == HAL_OK &&
           rx.IDE == tx.IDE && rx.RTR == tx.RTR && rx.StdId == tx.StdId &&
           rx.DLC == tx.DLC && received[0] == sent[0] && received[1] == sent[1];
}

}  // 匿名命名空间

extern "C" void HAL_CAN_MspInit(CAN_HandleTypeDef *handle)
{
    if (handle->Instance != CAN1) {
        return;
    }

    __HAL_RCC_GPIOA_CLK_ENABLE();
    __HAL_RCC_CAN1_CLK_ENABLE();

    GPIO_InitTypeDef pin{};
    pin.Pin = GPIO_PIN_11;
    pin.Mode = GPIO_MODE_INPUT;
    pin.Pull = GPIO_PULLUP;
    HAL_GPIO_Init(GPIOA, &pin);

    pin.Pin = GPIO_PIN_12;
    pin.Mode = GPIO_MODE_AF_PP;
    pin.Pull = GPIO_NOPULL;
    pin.Speed = GPIO_SPEED_FREQ_HIGH;
    HAL_GPIO_Init(GPIOA, &pin);
}

CanBus::StartupResult CanBus::start(bool silent)
{
    const bool loopbackPassed = checkLoopback();
    HAL_CAN_DeInit(&can);
    canErrors = 0;
    canLastError = 0;
    const Mode mode = silent ? Mode::Silent : Mode::Normal;
    const bool listening = startInMode(silent ? CAN_MODE_SILENT : CAN_MODE_NORMAL);
    return {loopbackPassed, listening, mode};
}

bool CanBus::receive(Frame &frame)
{
    if (HAL_CAN_GetRxFifoFillLevel(&can, CAN_RX_FIFO0) == 0) {
        return false;
    }

    CAN_RxHeaderTypeDef header{};
    if (HAL_CAN_GetRxMessage(&can, CAN_RX_FIFO0, &header, frame.data) != HAL_OK) {
        recordReceiveFailure();
        return false;
    }

    frame.extended = header.IDE == CAN_ID_EXT;
    frame.id = frame.extended ? header.ExtId : header.StdId;
    frame.remote = header.RTR == CAN_RTR_REMOTE;
    frame.size = header.DLC;
    return true;
}

uint32_t CanBus::errorCount()
{
    return canErrors;
}

uint32_t CanBus::lastError()
{
    return canLastError;
}

const char *CanBus::modeName(Mode mode)
{
    return mode == Mode::Silent ? "silent" : "normal";
}
