#include "stm32f1xx_hal.h"

extern "C" const uint16_t __drive_epochs_start[];
extern "C" const uint16_t __drive_epochs_end[];

uint32_t nextDriveEpoch()
{
    // One halfword is consumed at boot, before any motor command can be processed.
    // A completely or partially programmed slot is never reused.
    const auto start = reinterpret_cast<uintptr_t>(__drive_epochs_start);
    const auto end = reinterpret_cast<uintptr_t>(__drive_epochs_end);
    auto next = start;
    for (auto address = start; address < end; address += sizeof(uint16_t)) {
        if (*reinterpret_cast<volatile const uint16_t *>(address) != 0xffff) {
            next = address + sizeof(uint16_t);
        }
    }
    if (next >= end || HAL_FLASH_Unlock() != HAL_OK) {
        return 0;
    }
    const auto status = HAL_FLASH_Program(FLASH_TYPEPROGRAM_HALFWORD, static_cast<uint32_t>(next), 0);
    HAL_FLASH_Lock();
    if (status != HAL_OK || *reinterpret_cast<volatile const uint16_t *>(next) != 0) {
        return 0;
    }
    return static_cast<uint32_t>((next - start) / sizeof(uint16_t) + 1);
}
