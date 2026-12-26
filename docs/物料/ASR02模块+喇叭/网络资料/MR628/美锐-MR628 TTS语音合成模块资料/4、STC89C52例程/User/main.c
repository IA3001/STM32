/*
1.项目名称：MR628语音合成模块测试程序
2.显示模块：无
3.使用软件：keil4 for 51或keil5 for 51
4.配套上位机：无
5.项目组成：MR628语音合成模块
6.项目功能：将文字转为语音读出来
7.主要原理：具体参考MR628数据手册
接线定义:(此例程使用的晶振为11.0592M)
	红线--5V
	黄线--P3.1
	黑线--GND
*/
#include "main.h"
#include "stdio.h"
#include "delay.h"
#include "stdio.h"


void UART_Init(void)		//9600bps@11.0592MHz
{
	SCON = 0x50;		//8位数据,可变波特率
	TMOD |= 0x20;		//设定定时器1为8位自动重装方式
	TL1 = 0xFD;		//设定定时初值
	TH1 = 0xFD;		//设定定时器重装值
	ET1 = 0;		//禁止定时器1中断
	TR1 = 1;		//启动定时器1
	ES = 1;
	EA = 1;
}

void UART_SendData(u8 dat )
{
	SBUF = dat;
	while(TI == 0);
	TI = 0;
}

void UART_SendString(char *s)
{
	while (*s)              
	{
		UART_SendData(*s++);
	}
}


void main(void)
{
	UART_Init();
	
	while(1)
	{             
		//<I>18  提示音 1
		//<I>19  提示音 2
		UART_SendString("<I>18");//播放提示音1
		delay_ms(2000);
		//<M>1  背景音乐 1
		//<M>2  背景音乐 2
		//<M>0  关闭音乐
		UART_SendString("<M>1");//背景音乐 1
		delay_ms(50);
		UART_SendString("<G>欢迎使用MR628语音合成模块");//发送语音合成指令
		delay_ms(8000);
		UART_SendString("<M>0");//关闭背景音乐
		delay_ms(50);
		UART_SendString("<G>欢迎使用MR628语音合成模块");//发送语音合成指令
		delay_ms(6000);
//		UART_SendString("<C>");//取消合成
//		delay_ms(50);
	}
}

void UART_Isr() interrupt 4
{
    if (RI)
    {
        RI = 0;  
	}
}

