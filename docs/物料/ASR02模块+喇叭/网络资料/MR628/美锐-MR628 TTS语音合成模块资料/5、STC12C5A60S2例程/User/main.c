/*
1.项目名称：MR628语音合成模块STC12C5A60S2测试程序
2.显示模块：无
3.使用软件：keil4 for 51或keil5 for 51
4.配套上位机：无
5.项目组成：MR628语音合成模块
6.项目功能：将文字转为语音读出来
7.主要原理：具体参考MR628数据手册
接线定义:(此例程使用的晶振为11.0592M)
	红线--5V
	黄线--P1.3
	黑线--GND
*/
#include "main.h"
#include "stdio.h"
#include "delay.h"
#include "stdio.h"


#define S2RI  0x01          //S2CON.0
#define S2TI  0x02          //S2CON.1
#define S2RB8 0x04          //S2CON.2
#define S2TB8 0x08          //S2CON.3

sfr AUXR  = 0x8e;           //Auxiliary register
sfr S2CON = 0x9a;           //UART2 control register
sfr S2BUF = 0x9b;           //UART2 data buffer
sfr BRT   = 0x9c;           //Baudrate generator
sfr IE2   = 0xaf;           //Interrupt control

void UART2_Init(void)		//9600bps@11.0592MHz
{
	AUXR &= 0xF7;		//波特率不倍速
	S2CON = 0x50;		//8位数据,可变波特率
	AUXR &= 0xFB;		//独立波特率发生器时钟为Fosc/12,即12T
	BRT = 0xFD;		//设定独立波特率发生器重装值
	AUXR |= 0x10;		//启动独立波特率发生器
	ES = 1;
	EA = 1;
}

//串口2发送一字节数据
void UART2_SendByte(u8 DAT)
{
	S2BUF = DAT;
	while((S2CON & 0X02) == 0);
	S2CON &= ~0X02;
}

//串口2发送字符串数据
void UART2_SendString(u8 *s)
{
	while (*s)
	{
		UART2_SendByte(*s++);
	}
}

//串口2中断
void URAT2_Isr() interrupt 8
{
	if(S2CON & S2RI)
	{
		S2CON &= ~S2RI;
	}

}


void main(void)
{
	UART2_Init();

	while(1)
	{
		//<I>18  提示音 1
		//<I>19  提示音 2
		UART2_SendString("<I>18");//播放提示音1
		delay_ms(2000);
		//<M>1  背景音乐 1
		//<M>2  背景音乐 2
		//<M>0  关闭音乐
		UART2_SendString("<M>1");//背景音乐 1
		delay_ms(50);
		UART2_SendString("<G>欢迎使用MR628语音合成模块");//发送语音合成指令
		delay_ms(8000);
		UART2_SendString("<M>0");//关闭背景音乐
		delay_ms(50);
		UART2_SendString("<G>欢迎使用MR628语音合成模块");//发送语音合成指令
		delay_ms(6000);
//		UART2_SendString("<C>");//取消合成
//		delay_ms(50);
	}
}



