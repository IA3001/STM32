#pragma once

#include <cstdint>

struct GPIO_TypeDef { unsigned output = 0; unsigned alternate = 0; };
struct GPIO_InitTypeDef { uint32_t Pin, Mode, Pull, Speed; };
enum GPIO_PinState { GPIO_PIN_RESET, GPIO_PIN_SET };
inline constexpr unsigned GPIO_PIN_0 = 1u << 0, GPIO_PIN_1 = 1u << 1,
    GPIO_PIN_3 = 1u << 3, GPIO_PIN_4 = 1u << 4, GPIO_PIN_6 = 1u << 6, GPIO_PIN_7 = 1u << 7;
inline constexpr unsigned GPIO_MODE_OUTPUT_PP = 0, GPIO_MODE_AF_PP = 1,
    GPIO_SPEED_FREQ_HIGH = 0, GPIO_NOPULL = 0;
struct TIM_TypeDef { unsigned preload[2]{}, active[2]{}; };
struct TIM_HandleTypeDef {
    TIM_TypeDef *Instance;
    struct { uint32_t Prescaler, CounterMode, Period, ClockDivision, RepetitionCounter, AutoReloadPreload; } Init;
};
struct TIM_OC_InitTypeDef { uint32_t OCMode, Pulse, OCPolarity, OCFastMode; };
enum HAL_StatusTypeDef { HAL_OK, HAL_ERROR };
inline constexpr unsigned TIM_CHANNEL_1 = 0, TIM_CHANNEL_2 = 1, TIM_COUNTERMODE_UP = 0,
    TIM_CLOCKDIVISION_DIV1 = 0, TIM_AUTORELOAD_PRELOAD_ENABLE = 0,
    TIM_OCMODE_PWM1 = 0, TIM_OCPOLARITY_HIGH = 0, TIM_OCFAST_DISABLE = 0;
extern GPIO_TypeDef *const GPIOB, *const GPIOC;
extern TIM_TypeDef *const TIM4;
void HAL_GPIO_WritePin(GPIO_TypeDef *, uint16_t, GPIO_PinState);
void HAL_GPIO_Init(GPIO_TypeDef *, GPIO_InitTypeDef *);
HAL_StatusTypeDef HAL_TIM_PWM_Start(TIM_HandleTypeDef *, unsigned);
inline HAL_StatusTypeDef HAL_TIM_PWM_Init(TIM_HandleTypeDef *) { return HAL_OK; }
inline HAL_StatusTypeDef HAL_TIM_PWM_ConfigChannel(TIM_HandleTypeDef *, TIM_OC_InitTypeDef *, unsigned) { return HAL_OK; }
inline uint32_t HAL_RCC_GetPCLK1Freq() { return 8000000; }
uint32_t HAL_GetTick();
inline void __HAL_RCC_GPIOB_CLK_ENABLE() {}
inline void __HAL_RCC_GPIOC_CLK_ENABLE() {}
inline void __HAL_RCC_TIM4_CLK_ENABLE() {}
inline void __HAL_TIM_SET_COMPARE(TIM_HandleTypeDef *timer, unsigned channel, unsigned duty)
{
    timer->Instance->preload[channel] = duty;
}
inline void __DSB() {}
inline uint32_t __get_PRIMASK() { return 0; }
inline void __disable_irq() {}
inline void __set_PRIMASK(uint32_t) {}
