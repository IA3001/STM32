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

struct ADC_TypeDef { uint32_t CR2 = 0, SR = 0, DR = 0; };
struct ADC_HandleTypeDef {
    ADC_TypeDef *Instance;
    struct {
        uint32_t DataAlign, ScanConvMode, ContinuousConvMode, NbrOfConversion,
                 DiscontinuousConvMode, NbrOfDiscConversion, ExternalTrigConv;
    } Init;
};
struct ADC_ChannelConfTypeDef { uint32_t Channel, Rank, SamplingTime; };
extern ADC_TypeDef *const ADC3;
extern GPIO_TypeDef *const GPIOF;
inline constexpr unsigned RESET = 0, DISABLE = 0, GPIO_PIN_8 = 1u << 8, GPIO_MODE_ANALOG = 2,
    RCC_ADCPCLK2_DIV2 = 0, ADC_DATAALIGN_RIGHT = 0, ADC_SCAN_DISABLE = 0, ADC_SOFTWARE_START = 0,
    ADC_CHANNEL_6 = 6, ADC_REGULAR_RANK_1 = 1, ADC_SAMPLETIME_239CYCLES_5 = 0,
    ADC_CR2_ADON = 1u, ADC_CR2_EXTTRIG = 1u << 20, ADC_CR2_SWSTART = 1u << 22, ADC_FLAG_EOC = 1u << 1;
inline void __HAL_RCC_GPIOF_CLK_ENABLE() {}
inline void __HAL_RCC_ADC3_CLK_ENABLE() {}
inline void __HAL_RCC_ADC_CONFIG(unsigned) {}
inline HAL_StatusTypeDef HAL_ADC_Init(ADC_HandleTypeDef *) { return HAL_OK; }
inline HAL_StatusTypeDef HAL_ADC_ConfigChannel(ADC_HandleTypeDef *, ADC_ChannelConfTypeDef *) { return HAL_OK; }
HAL_StatusTypeDef HAL_ADCEx_Calibration_Start(ADC_HandleTypeDef *);
HAL_StatusTypeDef HAL_ADC_Start(ADC_HandleTypeDef *);
HAL_StatusTypeDef HAL_ADC_Stop(ADC_HandleTypeDef *);
uint32_t HAL_ADC_GetValue(ADC_HandleTypeDef *);
#define __HAL_ADC_GET_FLAG(handle, flag) ((handle)->Instance->SR & (flag))
#define __HAL_ADC_CLEAR_FLAG(handle, flag) ((handle)->Instance->SR &= ~(flag))
#define SET_BIT(reg, mask) ((reg) |= (mask))
#define CLEAR_BIT(reg, mask) ((reg) &= ~(mask))

struct DWT_Type { uint32_t CYCCNT = 0, CTRL = 0; };
struct CoreDebug_Type { uint32_t DEMCR = 0; };
struct EXTI_TypeDef { uint32_t IMR = 0, FTSR = 0, RTSR = 0, PR = 0; };
extern DWT_Type *const DWT;
extern CoreDebug_Type *const CoreDebug;
extern EXTI_TypeDef *const EXTI;
extern GPIO_TypeDef *const GPIOG;
extern uint32_t SystemCoreClock;
inline constexpr unsigned GPIO_PIN_11 = 1u << 11, GPIO_MODE_INPUT = 3,
    GPIO_MODE_IT_RISING_FALLING = 4, GPIO_PULLUP = 1, EXTI15_10_IRQn = 40,
    CoreDebug_DEMCR_TRCENA_Msk = 1u << 24, DWT_CTRL_CYCCNTENA_Msk = 1u;
inline void __HAL_RCC_GPIOG_CLK_ENABLE() {}
inline void __HAL_RCC_AFIO_CLK_ENABLE() {}
inline void HAL_NVIC_SetPriority(int, unsigned, unsigned) {}
inline void HAL_NVIC_EnableIRQ(int) {}
inline void __HAL_GPIO_EXTI_CLEAR_IT(unsigned pin) { EXTI->PR &= ~pin; }
GPIO_PinState HAL_GPIO_ReadPin(GPIO_TypeDef *, uint16_t);
