/*****************************************************************************************/
/*                                                                                       */
/*                  版权所有：沈阳市网联通信规划设计有限公司                              */
/*                  代码用途：2026年11月 STM32嵌入式实训教学代码                           */
/*                  开发人员：程国辉 刘艳 陈小寒                                          */
/*                  联系方式：908536420  3512904089  917774936                            */
/*                  文件名称：usart.h
/*                  功能描述：usart驱动头文件
/*                  开发时间：2026年11月                                                  */
/*                                                                                       */
/*****************************************************************************************/
#ifndef __USART_H
#define __USART_H
#include "stdio.h"	
#include "sys.h" 
#include "string.h"

#define USART_REC_LEN  			256	//定义最大接收字节数 256
#define EN_USART1_RX 			1		//使能（1）/禁止（0）串口1接收

#define USART1_RXBUFF_SIZE   1024              //定义串口1 接收缓冲区大小 1024字节
#define USART1_TXBUFF_SIZE   300              //定义串口1 接收缓冲区大小 1024字节

extern u8  USART_RX_BUF[USART_REC_LEN]; //接收缓冲,最大USART_REC_LEN个字节.末字节为换行符 
extern u16 USART_RX_STA;         		//接收状态标记


//如果想串口中断接收，请不要注释以下宏定义
void usart_Init(u32 bound);
//串口1发送一个字节
void Usart1_SendByte(u8 val);
//串口1发送一个数据包
void Usart1_SendBuf(u8 *buf,u8 len);

//串口1发送一个字符串
void Usart1_SendString(u8 *str);


#endif


