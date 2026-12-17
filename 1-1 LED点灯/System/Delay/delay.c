/*****************************************************************************************/
/*                                                                                       */
/*                  版权所有：沈阳市网联通信规划设计有限公司                              */
/*                  代码用途：2026年11月 STM32嵌入式实训教学代码                           */
/*                  开发人员：程国辉 刘艳 陈小寒                                          */
/*                  联系方式：908536420  3512904089  917774936                            */
/*                  文件名称：delay.c
/*                  功能描述：SysTick 延时驱动，支持 裸机
/*                  开发时间：2026年11月                                                  */
/*                                                                                       */
/*****************************************************************************************/
#include "delay.h"

/* 如果使用操作系统，则包含 OS 相关头文件 */
#if SYSTEM_SUPPORT_OS
#include "includes.h"    // UCOS 操作系统相关头文件
#endif

/* 延时基础倍乘数 */
static u8  fac_us = 0;    // 微秒延时倍乘数
static u16 fac_ms = 0;   // 毫秒延时倍乘数（OS 下为每个节拍的 ms 数）

#if SYSTEM_SUPPORT_OS    // 支持操作系统（UCOSII / UCOSIII）

/* -------------------------- UCOSII 系统宏定义 -------------------------- */
#ifdef OS_CRITICAL_METHOD
#define delay_osrunning     OSRunning       // 系统运行标志
#define delay_ostickspersec OS_TICKS_PER_SEC // 系统时钟节拍率
#define delay_osintnesting  OSIntNesting    // 中断嵌套计数
#endif

/* -------------------------- UCOSIII 系统宏定义 -------------------------- */
#ifdef CPU_CFG_CRITICAL_METHOD
#define delay_osrunning     OSRunning
#define delay_ostickspersec OSCfg_TickRate_Hz
#define delay_osintnesting  OSIntNestingCtr
#endif

/**
 * @brief  锁定任务调度，防止微秒延时被打断
 * @param  无
 * @return 无
 */
void delay_osschedlock(void)
{
#ifdef CPU_CFG_CRITICAL_METHOD    // UCOSIII
    OS_ERR err;
    OSSchedLock(&err);
#else                            // UCOSII
    OSSchedLock();
#endif
}

/**
 * @brief  解锁任务调度，恢复系统正常运行
 * @param  无
 * @return 无
 */
void delay_osschedunlock(void)
{
#ifdef CPU_CFG_CRITICAL_METHOD
    OS_ERR err;
    OSSchedUnlock(&err);
#else
    OSSchedUnlock();
#endif
}

/**
 * @brief  调用系统自带延时函数
 * @param  ticks: 系统节拍数
 * @return 无
 */
void delay_ostimedly(u32 ticks)
{
#ifdef CPU_CFG_CRITICAL_METHOD
    OS_ERR err;
    OSTimeDly(ticks, OS_OPT_TIME_PERIODIC, &err);
#else
    OSTimeDly(ticks);
#endif
}

/**
 * @brief  SysTick 中断服务函数（系统时钟节拍）
 * @param  无
 * @return 无
 */
void SysTick_Handler(void)
{
    if (delay_osrunning == 1)  // 系统已启动
    {
        OSIntEnter();          // 进入中断
        OSTimeTick();          // 系统时钟处理
        OSIntExit();           // 触发任务切换
    }
}
#endif

/**
 * @brief  延时初始化函数（配置 SysTick 时钟）
 * @note   时钟源 = HCLK / 8
 * @return 无
 */
void delay_init(void)
{
#if SYSTEM_SUPPORT_OS
    u32 reload;
#endif
    // SysTick 时钟 = 系统时钟 8 分频
    SysTick_CLKSourceConfig(SysTick_CLKSource_HCLK_Div8);

    fac_us = SystemCoreClock / 8000000;  // 1us 所需计数值

#if SYSTEM_SUPPORT_OS
    reload = SystemCoreClock / 8000000;
    reload *= 1000000 / delay_ostickspersec;  // 根据系统节拍配置重装载值
    fac_ms = 1000 / delay_ostickspersec;     // 系统最小延时单位

    SysTick->CTRL |= SysTick_CTRL_TICKINT_Msk;  // 开启中断
    SysTick->LOAD = reload;                     // 设置重装载值
    SysTick->CTRL |= SysTick_CTRL_ENABLE_Msk;   // 使能 SysTick

#else
    fac_ms = (u16)fac_us * 1000;  // 裸机：1ms = 1000us
#endif
}

#if SYSTEM_SUPPORT_OS    // 操作系统版本 微秒延时

/**
 * @brief  微秒级延时（支持操作系统）
 * @param  nus: 延时微秒数
 * @return 无
 */
void delay_us(u32 nus)
{
    u32 ticks;
    u32 told, tnow, tcnt = 0;
    u32 reload = SysTick->LOAD;

    ticks = nus * fac_us;

    delay_osschedlock();        // 锁定调度
    told = SysTick->VAL;

    while (1)
    {
        tnow = SysTick->VAL;
        if (tnow != told)
        {
            if (tnow < told)
                tcnt += told - tnow;
            else
                tcnt += reload - tnow + told;

            told = tnow;
            if (tcnt >= ticks) break;
        }
    };

    delay_osschedunlock();      // 恢复调度
}

/**
 * @brief  毫秒级延时（支持操作系统）
 * @param  nms: 延时毫秒数
 * @return 无
 */
void delay_ms(u16 nms)
{
    // 系统运行且无中断嵌套
    if (delay_osrunning && delay_osintnesting == 0)
    {
        if (nms >= fac_ms)
        {
            delay_ostimedly(nms / fac_ms);  // 系统延时
        }
        nms %= fac_ms;
    }
    delay_us((u32)(nms * 1000));  // 剩余时间用微秒延时
}

#else  // 裸机版本 无操作系统

/**
 * @brief  裸机微秒级延时
 * @param  nus: 延时微秒数
 * @return 无
 */
void delay_us(u32 nus)
{
    u32 temp;

    SysTick->LOAD = nus * fac_us;   // 设置重装载值
    SysTick->VAL = 0x00;            // 清空计数器
    SysTick->CTRL |= SysTick_CTRL_ENABLE_Msk;  // 开始计数

    do
    {
        temp = SysTick->CTRL;
    } while ((temp & 0x01) && !(temp & (1 << 16)));  // 等待时间到达

    SysTick->CTRL &= ~SysTick_CTRL_ENABLE_Msk;  // 关闭计数器
    SysTick->VAL = 0X00;                        // 清空计数器
}

/**
 * @brief  裸机毫秒级延时
 * @param  nms: 延时毫秒数
 * @return 无
 */
void delay_ms(u16 nms)
{
    u32 temp;

    SysTick->LOAD = (u32)nms * fac_ms;
    SysTick->VAL = 0x00;
    SysTick->CTRL |= SysTick_CTRL_ENABLE_Msk;

    do
    {
        temp = SysTick->CTRL;
    } while ((temp & 0x01) && !(temp & (1 << 16)));

    SysTick->CTRL &= ~SysTick_CTRL_ENABLE_Msk;
    SysTick->VAL = 0X00;
}

#endif
