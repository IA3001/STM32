/*
1.项目名称：MR628语音合成模块STM32F103ZET6测试程序
2.显示模块：无
3.使用软件：keil5 for ARM
4.配套上位机：无
5.项目组成：MR628语音合成模块
6.项目功能：将文字转为语音读出来
7.主要原理：具体参考MR628数据手册
接线定义:
	红线--5V
	黄线--PB10
	黑线--GND
*/
#include "sys.h"
#include "delay.h"
#include "stdio.h"
#include "usart.h"



int main(void)
{
	NVIC_PriorityGroupConfig(NVIC_PriorityGroup_2);//设置中断优先级分组为组2：2位抢占优先级，2位响应优先级
	delay_init();
	USART3_Init(9600);
	while(1)
	{
		//<I>18  提示音 1
		//<I>19  提示音 2
		printf("<I>18");//播放提示音1
		delay_ms(1000);
		delay_ms(1000);
		//<M>1  背景音乐 1
		//<M>2  背景音乐 2
		//<M>0  关闭音乐
		printf("<M>1");//背景音乐 1
		delay_ms(50);
		printf("<G>欢迎使用MR628语音合成模块");//发送语音合成指令
		delay_ms(1500);
		delay_ms(1500);
		delay_ms(1500);
		delay_ms(1500);
		delay_ms(1500);
		printf("<M>0");//关闭背景音乐
		delay_ms(50);
		printf("<G>欢迎使用MR628语音合成模块");//发送语音合成指令
		delay_ms(1500);
		delay_ms(1500);
		delay_ms(1500);
		delay_ms(1500);
//		printf("<C>");//取消合成
//		delay_ms(50);
	}
}


