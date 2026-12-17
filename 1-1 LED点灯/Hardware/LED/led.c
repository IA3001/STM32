/*****************************************************************************************/
/*                                                                                       */
/*                  版权所有：沈阳市网联通信规划设计有限公司                              */
/*                  代码用途：2026年11月 STM32嵌入式实训教学代码                           */
/*                  开发人员：程国辉 刘艳 陈小寒                                          */
/*                  联系方式：908536420  3512904089  917774936                            */
/*                  文件名称：led.c
/*                  功能描述：LED驱动实现文件（最简版 PB5 PE5）
/*                  开发时间：2026年11月                                                  */
/*                                                                                       */
/*****************************************************************************************/
#include "led.h"
#include "delay.h"
#include "usart.h"

/*************************************************
* 函数名称：LED_Init
* 功能描述：LED初始化，配置PB5、PE5为推挽输出
* 输入参数：无
* 输出参数：无
* 备注    ：默认输出高电平，LED熄灭
*************************************************/
void LED_Init(void)
{
    GPIO_InitTypeDef GPIO_InitStructure;
	
    // 使能 GPIOB 和 GPIOE 时钟
    RCC_APB2PeriphClockCmd(RCC_APB2Periph_GPIOB | RCC_APB2Periph_GPIOE, ENABLE);
	
    // 配置 PB5 推挽输出
    GPIO_InitStructure.GPIO_Pin = GPIO_Pin_5;
    GPIO_InitStructure.GPIO_Mode = GPIO_Mode_Out_PP;
    GPIO_InitStructure.GPIO_Speed = GPIO_Speed_50MHz;
    GPIO_Init(GPIOB, &GPIO_InitStructure);
	
    // 配置 PE5 推挽输出
    GPIO_InitStructure.GPIO_Pin = GPIO_Pin_5;
    GPIO_Init(GPIOE, &GPIO_InitStructure);
	
    // 默认熄灭
    GPIO_SetBits(GPIOB, GPIO_Pin_5);
    GPIO_SetBits(GPIOE, GPIO_Pin_5);
	
    printf("LED初始化完成\r\n");          // 打印初始化状态
    printf("PB5 默认输出高电平（熄灭）\r\n");
    printf("PE5 默认输出高电平（熄灭）\r\n");
}

/*************************************************
* 函数名称：LED1_ON
* 功能描述：点亮LED1，PB5输出低电平
* 输入参数：无
* 输出参数：无
*************************************************/
void LED1_ON(void)
{
    GPIO_ResetBits(GPIOB, GPIO_Pin_5);
    printf("PB5 输出低电平 → LED1 点亮\r\n");
}

/*************************************************
* 函数名称：LED1_OFF
* 功能描述：熄灭LED1，PB5输出高电平
* 输入参数：无
* 输出参数：无
*************************************************/
void LED1_OFF(void)
{
    GPIO_SetBits(GPIOB, GPIO_Pin_5);
    printf("PB5 输出高电平 → LED1 熄灭\r\n");
}

/*************************************************
* 函数名称：LED2_ON
* 功能描述：点亮LED2，PE5输出低电平
* 输入参数：无
* 输出参数：无
*************************************************/
void LED2_ON(void)
{
    GPIO_ResetBits(GPIOE, GPIO_Pin_5);
    printf("PE5 输出低电平 → LED2 点亮\r\n");
}

/*************************************************
* 函数名称：LED2_OFF
* 功能描述：熄灭LED2，PE5输出高电平
* 输入参数：无
* 输出参数：无
*************************************************/
void LED2_OFF(void)
{
    GPIO_SetBits(GPIOE, GPIO_Pin_5);
    printf("PE5 输出高电平 → LED2 熄灭\r\n");
}

/*************************************************
* 函数名称：Lamp
* 功能描述：LED流水灯效果，依次点亮、依次熄灭
* 输入参数：无
* 输出参数：无
*************************************************/
void Lamp(void)
{
    // 依次点亮
    LED1_ON();
    delay_ms(100);
    
    LED2_ON();
    delay_ms(100);
	
    // 依次熄灭
    LED1_OFF();
    delay_ms(100);
    
    LED2_OFF();
    delay_ms(100);
    
    printf("----------------一轮流水灯结束----------------\r\n");
}

