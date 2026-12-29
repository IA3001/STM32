# 小车、蜂鸣器与风扇控制链路

这三条链路共用 `SmartCockpit` 设备协议。Android 车机和 Vue 孪生页面都通过同一组命令入口，STM32 固件再把命令转成 GPIO、PWM 和安全状态。

## 小车动力

```text
Android 车辆控制 / Vue 车端控制
  -> CarEnable 或 VehicleMotion
  -> IoTDA 命令代理 / CAN 0x1ABCDE02
  -> STM32 TruckCore
  -> HardwarePort::applyOutputs
  -> TB6612 + 左右轮 PWM/方向脚
  -> MotorArmed、SpeedPct、SafetyHold、CAN 心跳和页面回显
```

`VehicleMotion` 的 `throttle`、`steer` 和 `duration_ms` 先经过锁定状态、安全联锁和 500 ms 看门狗。STM32 心跳中的 `left`、`right` 是当前逻辑轮输出，负数表示后退，0 表示滑行。

### 小车控制术语

界面用「前进」「后退」表示行驶方向，「静止」表示车的状态，「停车」表示将输出归零的操作。「速度设定」用百分比表示指令大小，速度读数来自固件输出。

| 按钮 | 含义 | 界面 |
| --- | --- | --- |
| 前进 | 以指定速度向前 | 安卓和 Vue 固定 40%，持续 300 毫秒 |
| 后退 | 以指定速度向后 | 安卓固定 40%，持续 300 毫秒 |
| 停车 | 输出归零，保持动力解锁 | 安卓、Vue |
| 解锁动力 | 允许执行后续行驶指令 | 安卓、Vue |
| 停车并锁定 | 输出归零，锁定动力 | CAN 模拟器、安卓、Vue |
| 停车并解锁 | 输出归零，解锁动力 | CAN 模拟器 |
| 解锁并应用设置 | 解锁动力并应用速度设定、转向和持续时间 | CAN 模拟器，速度设定正数前进、负数后退 |

## 蜂鸣器

```text
Android 告警按钮 / Vue 蜂鸣器告警
  -> ActuatorAction{mode, alarm}
  -> IoTDA 命令代理 / CAN 0x1ABCDE03
  -> STM32 TruckCore
  -> PB8 高电平输出
  -> 200 ms 响、300 ms 停的脉冲
  -> alarm、beeper、SafetyHold、ActuatorMode 回读
```

`alarm` 只控制蜂鸣器请求。`mode=ALARM` 还会锁存 `SafetyHold`、关闭动力并要求重新解锁。心跳中的 `alarm` 表示请求状态，`beeper` 表示该次心跳采样时 PB8 的逻辑电平，两者含义不同。

## 风扇

```text
Android 边缘策略 / Vue 自动风扇按钮 / 孪生服务策略
  -> EdgePolicy{auto_fan, speed_limit_pct, auto_headlight}
  -> IoTDA 命令代理
  -> STM32 TruckCore 根据温度计算 FanPct
  -> 风扇 PWM
  -> FanPct、LampMask、Android 和 Vue 遥测回显
```

自动风扇按 30 °C 起转、45 °C 满速的线性曲线计算。关闭 `auto_fan` 后，固件保持当前风扇输出，不再根据新温度自动改写。

## 验收顺序

1. 在 Android 或 Vue 的虚拟/Mock 模式执行命令，确认命令回执和遥测状态变化。
2. 在 CAN 台架真实模式发送对应帧，先看适配器受理，再看 STM32 心跳的计数、最近帧和输出快照。
3. 小车确认左右轮实际动作和看门狗归零。
4. 蜂鸣器确认 PB8 脉冲和实际发声，同时确认 `ALARM` 会锁死动力。
5. 风扇确认 `FanPct` 与温度变化一致，再通过 Android 和 Vue 核对同一遥测值。

适配器受理、STM32 回读和实物动作是三个不同层次，页面必须分别显示。
