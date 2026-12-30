# SmartMine Co-Pilot v0.2 跨端协议契约

本文件是 [Spec #1](https://github.com/IA3001/STM32/issues/1) 落地后的跨端接口单一事实来源（#2）。#3–#9 由互不通气的实现者并行开发，字段名、类型、单位、范围和样例一律以本文件为准。要改接口，先改这里并跑通校验，再和受影响的端放进同一个 PR。

- 版本 v0.2.0（2026-12-26），对应集成分支 `feat/smartmine-v0.2`。
- 校验命令 `python tools/check_contract.py`（或 `uv run tools/check_contract.py`）。脚本从仓库根目录读取本文件，核对全部 JSON 样例可解析，并逐项比对 Issue #1、v0.1 的 `AmbientStrip` 接口和既有接线资料。退出码 0 表示通过，改完本文件必须重跑。
- 优先级：Issue #1 的规定 > 本文件 > 各模块 README。和官方手册冲突时，以 `docs/dev/` 下的华为云手册和芯片数据手册为准，并登记到 [5.3](#53-与既有资料不一致的处理)。

样例约定：时间用 UTC 的 ISO 8601 带毫秒，如 `2026-12-26T12:00:00.000Z`，只有 IoTDA 自己的 `event_time` 用平台格式 `20261226T120000Z`。带 `Pct`/`pct` 的百分比字段取 0–100，`SpeedPct` 例外，取 -100–100。样例里的设备 ID、命令 ID 都是示意值，不含真实凭据。

## 1. 链路与消息一览

```text
Android 车机 ──HTTPS: CreateCommand / ShowDeviceShadow──▶ 华为云 IoTDA ──MQTT──▶ STM32
Vue 大屏 ──HTTP + WebSocket──▶ 孪生服务(FastAPI) ──HTTPS(IoTDA SDK，仅 live)──▶ IoTDA
Android 车机 ──HTTP: 心跳 / DetectionEvent──▶ 孪生服务 ──WebSocket: 车队与告警──▶ Vue 大屏
CAN 台架(Python) ──USB-CAN──▶ STM32；STM32 ──USART1 心跳──▶ CAN 台架
```

| 编号 | 消息 | 发送方 → 接收方 | 载体 | 章节 |
| --- | --- | --- | --- | --- |
| M1 | 属性上报 | STM32 → IoTDA | MQTT `properties/report` | [2.2](#22-上报属性) |
| M2 | 设备影子查询 | 孪生服务、Android → IoTDA | HTTPS `ShowDeviceShadow` | [2.2](#22-上报属性) |
| M3 | 命令下发（5 条） | Android、孪生服务 → IoTDA → STM32 | HTTPS `CreateCommand` + MQTT | [2.3](#23-命令公共规则) |
| M4 | 命令回执 | STM32 → IoTDA → 调用方 | MQTT | [2.3](#23-命令公共规则) |
| M5 | CAN 控制帧 | CAN 台架 → STM32 | 扩展帧 500 kbit/s | [3](#3-can-扩展帧协议) |
| M6 | 串口心跳回执 | STM32 → CAN 台架 | USART1 115200 | [3.6](#36-串口心跳回执) |
| M7 | CAN 工具本地 HTTP | CAN 测试网页 ↔ Python 工具 | HTTP/JSON | [3.7](#37-can-测试工具本地-http-api) |
| M8 | 服务健康、车机心跳 | Android → 孪生服务 | HTTP | [6.3](#63-健康检查-get-apiv1health)、[6.4](#64-车机心跳-post-apiv1truckstruck_idheartbeat) |
| M9 | AI 检测事件 `DetectionEvent` | Android → 孪生服务 | HTTP | [6.5](#65-ai-检测事件上报-post-apiv1truckstruck_idevents)、[9](#9-ai-检测事件-detectionevent) |
| M10 | 围栏进出事件 | Vue → 孪生服务 | HTTP | [6.6](#66-围栏事件上报-post-apiv1truckstruck_idgeofence-events)、[8](#8-电子围栏与命中策略) |
| M11 | 双路镜头关联（占位） | Vue → 孪生服务 | HTTP | [6.7](#67-双路虚拟镜头关联占位-post-apiv1truckstruck_idcamera-links) |
| M12 | 遥测历史、车队快照 | Vue、Android ← 孪生服务 | HTTP | [6.8](#68-遥测历史-get-apiv1truckstruck_idtelemetry)、[6.9](#69-车队快照-get-apiv1fleet) |
| M13 | 派车、查询、复位、安全解除 | Vue → 孪生服务 | HTTP | [6.10](#610-派发任务-post-apiv1tasks)、[7](#7-调度任务与安全状态机) |
| M14 | 控制代理 | Vue → 孪生服务 → IoTDA | HTTP | [6.14](#614-控制代理-post-apiv1control-proxy) |
| M15 | 车队与告警广播 | 孪生服务 → Vue、Android | WebSocket | [10](#10-websocket-广播) |

## 2. IoTDA 物模型（SmartCockpit）

### 2.1 服务与类型约定

- 服务 ID `SmartCockpit`。产品协议选 `MQTT`，数据格式选 `JSON`。
- JSON 类型：`boolean` 只认 `true`/`false` 字面量，`int` 只认不带小数点和指数的十进制整数，`decimal` 是带一位小数的 JSON 数字，`enum` 是枚举字符串。字符串形式的 `"true"`、`"40"` 一律按类型错误处理。
- 属性只读（`method: R`）。平台不使用"属性设置"，控制一律走命令。
- 线上报文是 UTF-8 的 JSON，字段顺序不固定，平台下发的命令里 `paras` 可能排在最前。接收方按字段名取值，不按下标。

### 2.2 上报属性

设备每 1000 ms 向 `$oc/devices/{device_id}/sys/properties/report` 发布一次（QoS 0），订阅成功后立即先发一次。v0.2 固件没有 RTC，省略 `event_time`，平台以收到时间为准。`Temp`、`Humi` 在取得第一个有效采样前省略这两个键，之后保持最近一次有效值。

| 属性 | 类型 | JSON | 单位 | 范围 | 含义与取值规则 |
| --- | --- | --- | --- | --- | --- |
| `Temp` | decimal | number | °C | -20..80 | DHT11 温度，一位小数 |
| `Humi` | int | number | % | 0..100 | DHT11 相对湿度的整数部分 |
| `LightPct` | int | number | % | 0..100 | 光敏亮度百分比，100 最亮、0 最暗，由 PF8 的 ADC3_IN6 换算 |
| `AmbientOn` | boolean | bool | — | true / false | 氛围灯流水开关，与 `AmbientStrip` 回执一致 |
| `MotorArmed` | boolean | bool | — | true / false | 动力解锁状态，上电为 false |
| `SpeedPct` | int | number | % | -100..100 | 当前生效的油门输出百分比，正为前进、负为倒车。没有编码器，表示指令输出而不是实测车速；锁定或看门狗到期时为 0 |
| `FanPct` | int | number | % | 0..100 | 风扇 PWM 占空比 |
| `ActuatorMode` | enum | string | — | IDLE / LOAD / DUMP / ALARM | 装卸动作模式 |
| `SafetyHold` | boolean | bool | — | true / false | 安全联锁锁存，为 true 时强制停车并拒绝运动指令，见 [4.1](#41-安全锁运动看门狗与-safetyhold) |
| `LampMask` | int | number | — | 0..31 | 5 路功能灯位掩码，位定义见 [4.3](#43-功能灯位掩码-lampmask) |
| `BuzzerEnabled` | boolean | bool | — | true / false | 手动蜂鸣器请求，上电为 false |
| `BuzzerActive` | boolean | bool | — | true / false | 手动请求或告警请求已启用，整个鸣响周期内为 true |
| `BuzzerAlarmActive` | boolean | bool | — | true / false | `ActuatorAction.alarm` 或 CAN 执行器帧的鸣响请求 |

上报载荷：

```json
{"services":[{"service_id":"SmartCockpit","properties":{"Temp":23.4,"Humi":56,"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false}}]}
```

固件有 RTC 时在服务对象里带上 `event_time`（`yyyyMMddTHHmmssZ`，UTC），格式错误时平台改用自己的时间：

```json
{"services":[{"service_id":"SmartCockpit","event_time":"20261226T120000Z","properties":{"Temp":23.4,"Humi":56,"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false}}]}
```

应用侧用 `GET /v5/iot/{project_id}/devices/{device_id}/shadow` 读取（SDK 操作名 `ShowDeviceShadow`）。取 `shadow[]` 里 `service_id` 为 `SmartCockpit` 的那一项，读 `reported.properties` 和 `reported.event_time`。数值按 JSON 数字解析；官方样例的属性值是字符串，解析端要能容忍字符串形式的数值，现有车机就是这样做的。

```json
{"device_id":"1a2b3c4d5e_truck-02-board-01","shadow":[{"service_id":"SmartCockpit","reported":{"properties":{"Temp":23.4,"Humi":56,"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false},"event_time":"20261226T120000Z"},"version":18}]}
```

### 2.3 命令公共规则

| 方向 | 主题 | QoS | 说明 |
| --- | --- | --- | --- |
| 平台 → 设备 | `$oc/devices/{device_id}/sys/commands/request_id={request_id}` | 平台决定 | 设备订阅 `$oc/devices/{device_id}/sys/commands/#`，订阅 QoS 1 |
| 设备 → 平台 | `$oc/devices/{device_id}/sys/commands/response/request_id={request_id}` | 0 | 用下发时的同一个 `request_id` |
| 设备 → 平台 | `$oc/devices/{device_id}/sys/properties/report` | 0 | 属性上报，见 [2.2](#22-上报属性) |

`request_id` 长 1..64 个字符，字符集 `A-Za-z0-9_-`。保留消息、主题前缀不符或 `request_id` 非法时设备静默丢弃，不回执。

下发报文是 MQTT 载荷，也是应用侧 `CreateCommand` 的请求体：

```json
{"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}}
```

成功回执，`paras` 回显入参：

```json
{"result_code":0,"paras":{"armed":true}}
```

设备侧校验按顺序执行，任何一条不满足就整条拒绝，不执行一部分：

1. JSON 可解析，顶层恰好只有 `service_id`、`command_name`、`paras` 三个字段，多出字段也拒绝。
2. `service_id` 等于 `SmartCockpit`，`command_name` 在服务物模型的命令表中。
3. `paras` 是对象，恰好包含该命令定义的全部参数，不缺也不多。
4. 每个参数的 JSON 类型符合 [2.1](#21-服务与类型约定)，且在取值范围内。

| result_code | 含义 | paras | 触发条件 |
| --- | --- | --- | --- |
| 0 | 已执行 | 必带，回显入参 | 校验通过并已生效 |
| 1 | 参数校验失败 | 省略 | 上面四条任一不满足。和 v0.1 的 `AmbientStrip` 完全一致，报文就是 `{"result_code":1}` |
| 2 | 当前状态拒绝执行 | 省略 | `VehicleMotion` 在 `MotorArmed=false` 或 `SafetyHold=true` 时；`CarEnable` 的 `armed=true` 在 `SafetyHold=true` 时 |

调用方判定“车辆已确认”的条件：HTTP 200，`response.result_code` 是 JSON 整数 0，且 `response.paras` 的键、值和 JSON 类型与下发的 `paras` 完全一致（例如 `true` 不等于 `1`）。其余情况一律按未确认或被拒绝处理，见 [2.10](#210-应用侧调用与-iotda-错误)。重复下发同一条命令是安全的，各命令都按状态幂等处理。

### 2.4 AmbientStrip

v0.1 的命令，原样保留，行为不变。接口说明见[氛围灯控制接口](ambient-strip.md)。

| 参数 | 类型 | 必填 | 范围 | 说明 |
| --- | --- | --- | --- | --- |
| `on` | boolean | 是 | true / false | `true` 启用流水灯，`false` 关闭全部氛围灯。重复设置同一状态不改变灯效进度 |

```json
{"send":{"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":true}},"receipt":{"result_code":0,"paras":{"on":true}}}
```

把 `on` 传成字符串会被拒绝，v0.1 实测应用侧收到 `result_code=1`：

```json
{"send":{"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":"true"}},"receipt":{"result_code":1}}
```

v0.1 固件的失败回执，新的四条命令沿用同样的报文：

```json
{"result_code":1}
```

### 2.5 CarEnable

| 参数 | 类型 | 必填 | 范围 | 说明 |
| --- | --- | --- | --- | --- |
| `armed` | boolean | 是 | true / false | `true` 解锁动力；`false` 锁死，立即把油门和转向输出归零并点亮锁定灯 |

```json
{"send":{"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":false}},"receipt":{"result_code":0,"paras":{"armed":false}}}
```

上电默认 `MotorArmed=false`，只有收到 `armed=true` 才放行驱动。`SafetyHold=true` 时 `armed=true` 回 2，要先按 [4.1](#41-安全锁运动看门狗与-safetyhold) 解除联锁。`armed` 传成数字会被拒绝：

```json
{"send":{"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":1}},"receipt":{"result_code":1}}
```

```json
{"when":"SafetyHold=true","send":{"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":true}},"receipt":{"result_code":2}}
```

### 2.6 VehicleMotion

| 参数 | 类型 | 必填 | 范围 | 说明 |
| --- | --- | --- | --- | --- |
| `throttle` | int | 是 | -100..100 | 油门百分比，正为前进，负为倒车 |
| `steer` | int | 是 | -100..100 | 转向百分比，正为右转，负为左转，0 为直行 |
| `duration_ms` | int | 是 | 100..2000 | 期望持续的毫秒数 |

```json
{"send":{"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":-20,"duration_ms":300}},"receipt":{"result_code":0,"paras":{"throttle":40,"steer":-20,"duration_ms":300}}}
```

实际生效时长是 `min(duration_ms, 500)` 毫秒，受运动看门狗约束；要持续行驶，发送方以 200 ms 左右的周期连续下发。输出还受 `speed_limit_pct` 裁剪，回执回显的是入参，裁剪后的值看属性 `SpeedPct`。超出范围被拒绝：

```json
{"send":{"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":150,"steer":0,"duration_ms":300}},"receipt":{"result_code":1}}
```

`MotorArmed=false` 或 `SafetyHold=true` 时入参合法也回 2，输出保持为 0：

```json
{"when":"MotorArmed=false","send":{"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":300}},"receipt":{"result_code":2}}
```

### 2.7 ActuatorAction

| 参数 | 类型 | 必填 | 范围 | 说明 |
| --- | --- | --- | --- | --- |
| `mode` | enum | 是 | IDLE / LOAD / DUMP / ALARM | 装卸动作模式，同时更新属性 `ActuatorMode` |
| `alarm` | boolean | 是 | true / false | `true` 时蜂鸣器脉冲鸣响 |

```json
{"send":{"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"LOAD","alarm":false}},"receipt":{"result_code":0,"paras":{"mode":"LOAD","alarm":false}}}
```

`mode` 决定装卸灯和 `SafetyHold`，`alarm` 决定告警蜂鸣请求，两者共同决定氛围灯输出。`mode` 为 `ALARM` 会置位 `SafetyHold` 并锁定动力。独立固件用 `IDLE`、`LOAD` 或 `DUMP` 退出，受控固件由安全员通过 `DriveControl.clear_hold` 解除。完整映射见 [4.1](#41-安全锁运动看门狗与-safetyhold)。未定义的模式名被拒绝：

```json
{"send":{"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"STOP","alarm":true}},"receipt":{"result_code":1}}
```

### 2.8 EdgePolicy

| 参数 | 类型 | 必填 | 范围 | 说明 |
| --- | --- | --- | --- | --- |
| `auto_headlight` | boolean | 是 | true / false | 开启后光敏低于阈值自动点亮前照灯 |
| `auto_fan` | boolean | 是 | true / false | 开启后按温度自动调风扇占空比 |
| `speed_limit_pct` | int | 是 | 20..100 | 油门绝对值的上限百分比 |

```json
{"send":{"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":40}},"receipt":{"result_code":0,"paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":40}}}
```

策略整体替换，三个参数必须同时给全，上电默认 `{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100}`。关闭某项自动策略时，对应的灯和风扇保持当前状态不变。电子围栏通过这条命令下发限速和照明策略，见 [8](#8-电子围栏与命中策略)。`speed_limit_pct` 低于 20 被拒绝：

```json
{"send":{"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":10}},"receipt":{"result_code":1}}
```

### 2.9 物模型定义 JSON

下面是 `SmartCockpit` 服务的完整定义，字段结构取自《设备接入 IoTDA API 参考》的 `ServiceCapability`、`ServiceProperty`、`ServiceCommand` 各表。控制台手工配置时照表逐项填写；用 `UpdateProduct` 或本机 MCP 的 `update_product_model` 时，把它放进产品的 `service_capabilities` 数组，并保留产品里已有的其他服务。下发参数和响应参数都设为必填，和固件的严格校验一致。属性不设必填，因为首个有效采样前 `Temp`、`Humi` 可以不上报。

```json
{
  "service_id": "SmartCockpit",
  "service_type": "SmartCockpit",
  "description": "智慧矿卡车端服务",
  "option": "Mandatory",
  "properties": [
    {"property_name": "Temp", "data_type": "decimal", "required": false, "min": "-20", "max": "80", "step": 0.1, "unit": "°C", "method": "R", "description": "DHT11 温度"},
    {"property_name": "Humi", "data_type": "int", "required": false, "min": "0", "max": "100", "step": 1, "unit": "%", "method": "R", "description": "DHT11 相对湿度"},
    {"property_name": "LightPct", "data_type": "int", "required": false, "min": "0", "max": "100", "step": 1, "unit": "%", "method": "R", "description": "光敏亮度百分比，100 最亮"},
    {"property_name": "AmbientOn", "data_type": "boolean", "required": false, "method": "R", "description": "氛围灯流水开关"},
    {"property_name": "MotorArmed", "data_type": "boolean", "required": false, "method": "R", "description": "动力解锁状态"},
    {"property_name": "SpeedPct", "data_type": "int", "required": false, "min": "-100", "max": "100", "step": 1, "unit": "%", "method": "R", "description": "当前生效的油门输出百分比"},
    {"property_name": "FanPct", "data_type": "int", "required": false, "min": "0", "max": "100", "step": 1, "unit": "%", "method": "R", "description": "风扇 PWM 占空比"},
    {"property_name": "ActuatorMode", "data_type": "enum", "required": false, "enum_list": ["IDLE", "LOAD", "DUMP", "ALARM"], "method": "R", "description": "装卸动作模式"},
    {"property_name": "SafetyHold", "data_type": "boolean", "required": false, "method": "R", "description": "安全联锁锁存"},
    {"property_name": "LampMask", "data_type": "int", "required": false, "min": "0", "max": "31", "step": 1, "method": "R", "description": "5 路功能灯位掩码"},
    {"property_name": "BuzzerEnabled", "data_type": "boolean", "required": false, "method": "R", "description": "手动蜂鸣器请求"},
    {"property_name": "BuzzerActive", "data_type": "boolean", "required": false, "method": "R", "description": "蜂鸣器周期鸣响已启用"},
    {"property_name": "BuzzerAlarmActive", "data_type": "boolean", "required": false, "method": "R", "description": "执行器的蜂鸣器告警请求"}
  ],
  "commands": [
    {
      "command_name": "AmbientStrip",
      "paras": [{"para_name": "on", "data_type": "boolean", "required": true, "description": "true 启用流水灯，false 关闭"}],
      "responses": [{"response_name": "cmdResponses", "paras": [{"para_name": "on", "data_type": "boolean", "required": true}]}]
    },
    {
      "command_name": "CarEnable",
      "paras": [{"para_name": "armed", "data_type": "boolean", "required": true, "description": "true 解锁动力，false 锁死"}],
      "responses": [{"response_name": "cmdResponses", "paras": [{"para_name": "armed", "data_type": "boolean", "required": true}]}]
    },
    {
      "command_name": "VehicleMotion",
      "paras": [
        {"para_name": "throttle", "data_type": "int", "required": true, "min": "-100", "max": "100", "step": 1, "unit": "%", "description": "油门百分比，正前进负倒车"},
        {"para_name": "steer", "data_type": "int", "required": true, "min": "-100", "max": "100", "step": 1, "description": "转向百分比，正右转负左转"},
        {"para_name": "duration_ms", "data_type": "int", "required": true, "min": "100", "max": "2000", "step": 1, "unit": "ms", "description": "期望持续毫秒数"}
      ],
      "responses": [{"response_name": "cmdResponses", "paras": [
        {"para_name": "throttle", "data_type": "int", "required": true},
        {"para_name": "steer", "data_type": "int", "required": true},
        {"para_name": "duration_ms", "data_type": "int", "required": true}
      ]}]
    },
    {
      "command_name": "ActuatorAction",
      "paras": [
        {"para_name": "mode", "data_type": "enum", "required": true, "enum_list": ["IDLE", "LOAD", "DUMP", "ALARM"], "description": "装卸动作模式"},
        {"para_name": "alarm", "data_type": "boolean", "required": true, "description": "true 时蜂鸣器脉冲鸣响"}
      ],
      "responses": [{"response_name": "cmdResponses", "paras": [
        {"para_name": "mode", "data_type": "enum", "required": true, "enum_list": ["IDLE", "LOAD", "DUMP", "ALARM"]},
        {"para_name": "alarm", "data_type": "boolean", "required": true}
      ]}]
    },
    {
      "command_name": "EdgePolicy",
      "paras": [
        {"para_name": "auto_headlight", "data_type": "boolean", "required": true, "description": "光敏自动前照灯"},
        {"para_name": "auto_fan", "data_type": "boolean", "required": true, "description": "温度自动风扇"},
        {"para_name": "speed_limit_pct", "data_type": "int", "required": true, "min": "20", "max": "100", "step": 1, "unit": "%", "description": "油门绝对值上限百分比"}
      ],
      "responses": [{"response_name": "cmdResponses", "paras": [
        {"para_name": "auto_headlight", "data_type": "boolean", "required": true},
        {"para_name": "auto_fan", "data_type": "boolean", "required": true},
        {"para_name": "speed_limit_pct", "data_type": "int", "required": true}
      ]}]
    },
    {
      "command_name": "BuzzerControl",
      "paras": [{"para_name": "enabled", "data_type": "boolean", "required": true, "description": "手动开启或关闭蜂鸣器"}],
      "responses": [{"response_name": "cmdResponses", "paras": [{"para_name": "enabled", "data_type": "boolean", "required": true}]}]
    }
  ]
}
```

各条命令沿用响应名 `cmdResponses`。设备回执省略 `response_name`。

### 2.10 应用侧调用与 IoTDA 错误

Android 用华为云 SDK 的 `CreateCommand`，孪生服务在 live 模式用 Python SDK 的同名操作。对应的 REST 请求：

```http
POST /v5/iot/{project_id}/devices/{device_id}/commands
Content-Type: application/json
```

请求体就是各命令的 `send` 对象。设备在线且回执 `result_code=0` 时返回 200：

```json
{"command_id":"b1224afb-e9f0-4916-8220-b6bab568e888","response":{"result_code":0,"paras":{"throttle":40,"steer":-20,"duration_ms":300}},"error_code":null,"error_msg":null}
```

设备回了非零 `result_code` 时同样是 200，`response.result_code` 是设备给的值。设备没有在 20 秒内回执时，平台返回 200 并在 `error_code` 里给出超时码，`response` 为空：

```json
{"command_id":"b1224afb-e9f0-4916-8220-b6bab568e888","response":null,"error_code":"IOTDA.014111","error_msg":"Command request timed out. Check whether the device returns a response within the specified time after receiving the request."}
```

| 现象 | 在哪里看 | 调用方怎么处理 |
| --- | --- | --- |
| 设备 20 秒内未回执 | HTTP 200，`error_code` 为 `IOTDA.014111` | 按超时处理，孪生服务映射为 `IOTDA_TIMEOUT` |
| 设备离线或没有订阅命令主题 | HTTP 200，`error_code` 为 `IOTDA.014016`（设备不在线）或 `IOTDA.014112`（没有订阅 topic） | 按设备离线处理，映射为 `VEHICLE_OFFLINE` |
| 设备拒绝执行 | HTTP 200，`response.result_code` 为 1 或 2 | 映射为 `VEHICLE_REJECTED`，带上 `result_code` |
| 凭据无效或过期 | HTTP 401 | 提示重新导入凭据，映射为 `UNAUTHORIZED` |
| IAM 身份没有命令或影子权限 | HTTP 403 | 映射为 `FORBIDDEN` |
| 设备 ID 不存在 | HTTP 404 | 映射为 `NOT_FOUND` |

后三种是华为云 API 网关直接返回的错误体，不是设备回执。孪生服务的错误码见 [11](#11-错误码表)。

### 2.11 BuzzerControl

安卓「车辆控制」和 Vue「车端控制」的「开启蜂鸣器」「关闭蜂鸣器」分别下发 `enabled:true` 和 `enabled:false`。`enabled` 为必填布尔值，无单位。命令只设置手动鸣响请求，同一值重复下发保留当前脉冲相位。

```json
{"send":{"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":true}},"receipt":{"result_code":0,"paras":{"enabled":true}}}
```

```json
{"send":{"service_id":"SmartCockpit","command_name":"BuzzerControl","paras":{"enabled":"on"}},"receipt":{"result_code":1}}
```

开关回执按原 `request_id` 和 `enabled` 校验。新影子里的 `BuzzerEnabled` 用来核对手动命令，`BuzzerActive` 用来显示鸣响，`BuzzerAlarmActive` 为 true 时优先显示「告警鸣响中」。这三个属性是可选扩展，旧影子缺字段时显示等待回读。真实模式部署前，在对应的 IoTDA 产品里增加本节命令和三个属性。

## 3. CAN 扩展帧协议

### 3.1 总线参数与帧格式

- 速率 500 kbit/s，只使用扩展数据帧（29 位 ID）。标准帧和远程帧一律丢弃。
- 引脚 CAN1 的 `PA11` 为 RX、`PA12` 为 TX，战舰板 P9 跳线切到 CAN 收发器侧，总线两端各接 120 Ω 终端。
- v0.1 固件的 PCLK1 是 8 MHz（外部晶振直接作系统时钟），位时序为 BRP=1、每位 1+13+2 共 16 个时间量子，采样点 87.5%，得到 500 kbit/s。固件改用 72 MHz 时 PCLK1 变成 36 MHz，16 个时间量子除不尽，分频和位时序要一起改：课程版用的是 BRP=4、1+9+8（18 个时间量子，采样点约 56%）；沿用 13 个时间量子的时间段 1 时取 BRP=4、1+13+4（采样点约 78%）。速率必须保持 500 kbit/s。
- 帧简写成 `ID#数据`，例如 `1ABCDE01#01`。ID 是 8 位大写十六进制，数据每个字节两位大写十六进制。台架日志、串口心跳和本文都用这种写法。
- 每个字段占一个字节，没有多字节整数，不涉及字节序。有符号数用二进制补码。
- 台架结果里的 `frame` 对象与本文样例同形：

```json
{"id":"1ABCDE02","extended":true,"bitrate":500000,"dlc":4,"data":"013C0005"}
```

| 帧 ID | DLC | 数据字节（从 byte 0 起） | 对应的 IoTDA 命令 | 用途 |
| --- | --- | --- | --- | --- |
| `0x1ABCDE01` | 1 | `[on]` | `AmbientStrip` | 氛围灯开关，v0.1 已实现 |
| `0x1ABCDE02` | 4 | `[motor_action, throttle_int8, steer_int8, ttl_100ms]` | `CarEnable` / `VehicleMotion` | 动力解锁、锁定与运动 |
| `0x1ABCDE03` | 3 | `[actuator_mode_enum, alarm_flag, speed_limit_pct]` | `ActuatorAction` + `EdgePolicy` 的 `speed_limit_pct` | 装卸与告警动作、限速 |
| `0x1ABCDE04` | 1 | `[enabled]` | `BuzzerControl` | 手动蜂鸣器启停 |

| 帧 | 字节 | 字段 | 取值 | 含义 |
| --- | --- | --- | --- | --- |
| `0x1ABCDE01` | 0 | `on` | 0x00 / 0x01 | 关 / 开。其他值非法 |
| `0x1ABCDE02` | 0 | `motor_action` | 0x00 / 0x01 / 0x02 | 0x00 停车并锁定，0x01 解锁并应用设置，0x02 按指令运动或停车并保留动力锁状态 |
| `0x1ABCDE02` | 1 | `throttle_int8` | -100..100 | 补码，正为前进、负为倒车。其他值非法 |
| `0x1ABCDE02` | 2 | `steer_int8` | -100..100 | 补码，正为右转、负为左转。其他值非法 |
| `0x1ABCDE02` | 3 | `ttl_100ms` | 1..20 | 请求时长等于 `ttl_100ms` × 100 ms，对应 `duration_ms`，实际最多 500 ms。其他值非法 |
| `0x1ABCDE03` | 0 | `actuator_mode_enum` | 0x00 / 0x01 / 0x02 / 0x03 | IDLE / LOAD / DUMP / ALARM。其他值非法 |
| `0x1ABCDE03` | 1 | `alarm_flag` | 0x00 / 0x01 | 是否鸣响。其他值非法 |
| `0x1ABCDE03` | 2 | `speed_limit_pct` | 20..100 | 油门绝对值上限百分比，即 0x14..0x64。其他值非法 |
| `0x1ABCDE04` | 0 | `enabled` | 0x00 / 0x01 | 关闭 / 开启手动鸣响。其他值非法 |

### 3.2 0x1ABCDE01 氛围灯

接受条件与 v0.1 固件一致：扩展数据帧、DLC 为 1、数据字节不大于 1。效果等同 `AmbientStrip` 的 `on`。

```json
{"note":"开灯","on":true,"valid":true,"frame":{"id":"1ABCDE01","extended":true,"bitrate":500000,"dlc":1,"data":"01"}}
```

```json
{"note":"关灯","on":false,"valid":true,"frame":{"id":"1ABCDE01","extended":true,"bitrate":500000,"dlc":1,"data":"00"}}
```

```json
{"note":"数据字节只能是 00 或 01","valid":false,"reason":"on 超出取值","frame":{"id":"1ABCDE01","extended":true,"bitrate":500000,"dlc":1,"data":"02"}}
```

### 3.3 0x1ABCDE02 动力

`motor_action=0x01` 先执行 `CarEnable{armed:true}`，再执行 `VehicleMotion`。`0x00` 执行 `CarEnable{armed:false}`，后三字节仍须合法，其取值被忽略。`0x02` 只执行 `VehicleMotion`，供长按续发和松手停车使用。动力已锁定时，`0x02` 只增加 `can_rx`，执行计数和最近执行帧保持原值。`SafetyHold=true` 时整条动力帧丢弃，见 [4.1](#41-安全锁运动看门狗与-safetyhold)。

`ttl_100ms` 乘 100 对应 `duration_ms`，实际生效时长是 `min(ttl_100ms × 100, 500)` 毫秒。

```json
{"note":"解锁，前进 60%，直行，持续 500 ms","armed":true,"throttle":60,"steer":0,"ttl_100ms":5,"valid":true,"frame":{"id":"1ABCDE02","extended":true,"bitrate":500000,"dlc":4,"data":"013C0005"}}
```

```json
{"note":"解锁，倒车 60%，左转 50%，持续 300 ms","armed":true,"throttle":-60,"steer":-50,"ttl_100ms":3,"valid":true,"frame":{"id":"1ABCDE02","extended":true,"bitrate":500000,"dlc":4,"data":"01C4CE03"}}
```

```json
{"note":"停车并锁定，其余字段的取值被忽略","armed":false,"throttle":0,"steer":0,"ttl_100ms":1,"valid":true,"frame":{"id":"1ABCDE02","extended":true,"bitrate":500000,"dlc":4,"data":"00000001"}}
```

```json
{"note":"动力已解锁时前进 40%，直行，持续 300 ms","motion_only":true,"throttle":40,"steer":0,"ttl_100ms":3,"valid":true,"frame":{"id":"1ABCDE02","extended":true,"bitrate":500000,"dlc":4,"data":"02280003"}}
```

```json
{"note":"0x96 作为 int8 是 -106","valid":false,"reason":"throttle_int8 超出 -100..100","frame":{"id":"1ABCDE02","extended":true,"bitrate":500000,"dlc":4,"data":"01960005"}}
```

```json
{"note":"ttl_100ms 不能为 0","valid":false,"reason":"ttl_100ms 超出 1..20","frame":{"id":"1ABCDE02","extended":true,"bitrate":500000,"dlc":4,"data":"013C0000"}}
```

### 3.4 0x1ABCDE03 装卸、告警与限速

等同 `ActuatorAction{mode, alarm}` 加上只改 `speed_limit_pct` 的 `EdgePolicy`，`auto_headlight` 和 `auto_fan` 保持原值。`mode` 为 `ALARM` 时同样置位 `SafetyHold`。例如 `1ABCDE03#030128` 是告警、鸣响、限速 40%。

```json
{"note":"装料模式，不鸣响，限速 100%","mode":"LOAD","alarm":false,"speed_limit_pct":100,"valid":true,"frame":{"id":"1ABCDE03","extended":true,"bitrate":500000,"dlc":3,"data":"010064"}}
```

```json
{"note":"告警并鸣响，坡道限速区下发 40%","mode":"ALARM","alarm":true,"speed_limit_pct":40,"valid":true,"frame":{"id":"1ABCDE03","extended":true,"bitrate":500000,"dlc":3,"data":"030128"}}
```

```json
{"note":"模式枚举只定义到 0x03","valid":false,"reason":"actuator_mode_enum 超出 0x00..0x03","frame":{"id":"1ABCDE03","extended":true,"bitrate":500000,"dlc":3,"data":"040064"}}
```

```json
{"note":"限速下限是 20","valid":false,"reason":"speed_limit_pct 超出 20..100","frame":{"id":"1ABCDE03","extended":true,"bitrate":500000,"dlc":3,"data":"01000A"}}
```

### 3.5 非法帧处理

MQTT 命令和 CAN 帧进入同一个核心状态机，后到者覆盖先到者。STM32 使用 500 kbit/s 正常模式，由 CAN 控制器为收到的有效帧提供总线 ACK。固件的 CAN 业务接口接收控制帧，执行回执通过 USART1 心跳返回。

| 情况 | 处理 |
| --- | --- |
| 标准帧、远程帧、未定义的帧 ID | 丢弃，只计入 `can_rx` |
| DLC 与上表不符 | 丢弃，只计入 `can_rx` |
| 任一字节超出取值 | 整帧丢弃，不改变任何状态，只计入 `can_rx` |
| `SafetyHold=true` 时收到 0x1ABCDE02 | 整帧丢弃，只计入 `can_rx` |
| 动力锁定时收到 `motor_action=0x02` | 丢弃，只计入 `can_rx` |
| 已解锁时续发 `motor_action=0x02` | 应用运动并刷新看门狗，保持当前动力锁状态 |

### 3.6 串口心跳回执

台架在实板模式下靠 USART1（115200 8N1）的心跳行确认固件是否执行。v0.1 的行尾字段是 `last_ambient`，v0.2 扩展为下面的格式，每 1000 ms 输出一次。扩展心跳带 `motion_only=1` 供工具判断动力长按能力。支持蜂鸣器的固件先输出带蜂鸣器字段的扩展心跳，随后输出旧工具可读的原 v0.2 扩展行。

```text
heartbeat can_rx=12 ambient_cmds=2 motor_cmds=5 actuator_cmds=1 alarm=0 last_frame=1ABCDE02#013C0005 motor_armed=1 safety_hold=0 left=60 right=60 beeper=0 mode=IDLE motion_only=1 buzzer_cmds=0 buzzer_enabled=0 buzzer_active=0 buzzer_alarm_active=0
```

| 字段 | 含义 |
| --- | --- |
| `can_rx` | 主循环收到的全部 CAN 帧数，含非法帧 |
| `ambient_cmds` | 被接受的 0x1ABCDE01 帧数 |
| `motor_cmds` | 被接受的 0x1ABCDE02 帧数 |
| `actuator_cmds` | 被接受的 0x1ABCDE03 帧数 |
| `alarm` | STM32 当前蜂鸣器告警请求状态，`1` 表示 `ActuatorAction.alarm=true`，`0` 表示关闭。它表示固件状态，不等同于某一瞬间 PB8 的高低电平 |
| `last_frame` | 最近一条被接受的帧，`ID#数据` 简写；没有时为 `none` |
| `motor_armed` | 当前动力解锁状态 |
| `safety_hold` | 当前安全联锁状态 |
| `left` / `right` | 当前左右轮逻辑输出百分比，负数表示倒车，0 表示滑行 |
| `beeper` | 当前这一心跳时刻 PB8 逻辑输出，`1` 表示高电平 |
| `mode` | 当前执行器模式：`IDLE`、`LOAD`、`DUMP` 或 `ALARM` |
| `motion_only` | 可选能力标记，`1` 表示支持 `motor_action=0x02`。旧固件缺省，CAN 工具拒绝长按 |
| `buzzer_cmds` | 被接受的 0x1ABCDE04 帧数。该字段及下面三项是蜂鸣器支持的标记 |
| `buzzer_enabled` | 手动鸣响请求，等同 `BuzzerEnabled` |
| `buzzer_active` | 整个脉冲周期的鸣响状态，等同 `BuzzerActive` |
| `buzzer_alarm_active` | 告警鸣响请求，等同 `BuzzerAlarmActive` |

台架在独占的隔离总线上比对发送前后的心跳：`can_rx` 和对应命令计数各加 1（32 位回绕），其他可见命令计数不变，且 `last_frame` 等于所发帧（旧版氛围灯用 `last_ambient`）。任一条件不能归属到本次发送时，不确认；例如 `can_rx` 增加而对应计数不变，不能证明本次执行。超时、复位或计数断点后的迟到心跳不得用于确认重试，恢复边界见 [CAN 台架说明](../1-STM32/can-simulator/README.md#回读暂停与恢复由现场人员操作)。

### 3.7 CAN 测试工具本地 HTTP API

`python can_tool.py serve` 在 `http://127.0.0.1:8765/` 提供服务，只接受同源请求（校验 `Host` 与 `Origin`），请求体是不超过 256 字节的 JSON。v0.1 的结果字段全部保留，`status` 仍是 `simulated`、`adapter_accepted`、`firmware_confirmed`、`confirmation_failed`、`error` 之一。请求体里的 `mode` 是设备模式（`virtual` 或 `hardware`），所以 0x1ABCDE03 的模式参数改名为 `actuator_mode`。虚拟模式只更新软件里的状态，不模拟看门狗。台架网页和 CLI 使用相同的命令参数，CLI 打印的结果 JSON 与下面的响应同形，方便脚本核对。

#### `GET /api/can/status`

```json
{"virtual":{"mode":"virtual","ambient_light":"on","armed":false,"throttle":0,"steer":0,"actuator_mode":"IDLE","alarm":false,"speed_limit_pct":100},"hardware":null}
```

#### `POST /api/can/ambient`

v0.1 接口，保持不变。

```json
{"mode":"virtual","state":"on"}
```

```json
{"ok":true,"mode":"virtual","command":"ambient on","frame":{"id":"1ABCDE01","extended":true,"bitrate":500000,"dlc":1,"data":"01"},"adapter_accepted":false,"firmware":null,"status":"simulated","error":null,"ambient_light":"on"}
```

#### `POST /api/can/motion`

```json
{"mode":"virtual","armed":true,"throttle":60,"steer":0,"ttl_100ms":5}
```

```json
{"ok":true,"mode":"virtual","command":"motion armed throttle=60 steer=0 ttl=5","frame":{"id":"1ABCDE02","extended":true,"bitrate":500000,"dlc":4,"data":"013C0005"},"adapter_accepted":false,"firmware":null,"status":"simulated","error":null,"armed":true,"throttle":60,"steer":0}
```

#### `POST /api/can/actuator`

```json
{"mode":"virtual","actuator_mode":"ALARM","alarm":true,"speed_limit_pct":40}
```

```json
{"ok":true,"mode":"virtual","command":"actuator mode=ALARM alarm=on speed_limit=40","frame":{"id":"1ABCDE03","extended":true,"bitrate":500000,"dlc":3,"data":"030128"},"adapter_accepted":false,"firmware":null,"status":"simulated","error":null,"actuator_mode":"ALARM","alarm":true,"speed_limit_pct":40}
```

对含 `frame` 的结果，`transmit_attempted` 为 `false` 表示未调用硬件发送，`true` 仅表示已尝试；`adapter_accepted` 表示适配器明确受理，不代表总线送达或固件执行。回读暂停时的硬件请求返回 503、`status:"error"`、`transmit_attempted:false`；此前未确认的命令仍是执行未知。

POST 的成功响应是 HTTP 200。适配器受理后等不到固件确认是 503，`status` 为 `confirmation_failed`。`mode:"hardware"` 缺少硬件配置时也是 503，响应体是 `{"error":"The local service has no hardware configuration."}`。非法请求是 400，跨源是 403，未知路径是 404。实板模式下确认成功时 `firmware` 为解析后的心跳字段。

```json
{"can_rx":12,"ambient_cmds":2,"motor_cmds":5,"actuator_cmds":1,"last_frame":"1ABCDE02#013C0005"}
```

#### `POST /api/can/buzzer`

```json
{"mode":"virtual","enabled":true}
```

```json
{"ok":true,"mode":"virtual","command":"buzzer on","frame":{"id":"1ABCDE04","extended":true,"bitrate":500000,"dlc":1,"data":"01"},"adapter_accepted":false,"firmware":null,"status":"simulated","error":null,"buzzer_enabled":true,"buzzer_active":true,"buzzer_alarm_active":false}
```

真实设备模式在启用串口验证时先检查固件支持，再比对收到的帧、计数和手动鸣响请求。返回的 `buzzer_enabled`、`buzzer_active`、`buzzer_alarm_active` 也是 `GET /api/can/status` 的可选字段，未知时用 `null`。

### 3.8 0x1ABCDE04 手动蜂鸣器

扩展数据帧，DLC 为 1。`1ABCDE04#01` 开启、`1ABCDE04#00` 关闭，进入与 `BuzzerControl` 相同的固件逻辑。

```json
{"enabled":true,"valid":true,"frame":{"id":"1ABCDE04","extended":true,"bitrate":500000,"dlc":1,"data":"01"}}
```

```json
{"enabled":false,"valid":true,"frame":{"id":"1ABCDE04","extended":true,"bitrate":500000,"dlc":1,"data":"00"}}
```

```json
{"valid":false,"reason":"enabled 只接受 00 或 01","frame":{"id":"1ABCDE04","extended":true,"bitrate":500000,"dlc":1,"data":"02"}}
```

## 4. 车端语义

MQTT 命令和 CAN 帧最终落到同一组车端状态。Android 和大屏显示的是这些状态，孪生服务的 mock 模式也按这里的规则演化。

### 4.1 安全锁、运动看门狗与 SafetyHold

| 事件 | 车端行为 |
| --- | --- |
| 上电 | `MotorArmed=false`、`SafetyHold=false`、油门和转向为 0、`ActuatorMode=IDLE`，策略取 [4.2](#42-边缘自治默认参数) 的默认值 |
| 接受 `CarEnable{armed:true}` | `MotorArmed=true`，锁定灯灭 |
| 接受 `CarEnable{armed:false}` | `MotorArmed=false`，输出立即归零，锁定灯亮 |
| 接受 `VehicleMotion` | 设定油门和转向目标，看门狗重置为 `min(duration_ms, 500)` 毫秒 |
| 接受 0x1ABCDE02 且 `motor_action=0x01` | 先按 `CarEnable{armed:true}` 处理，再按 `VehicleMotion{throttle, steer, duration_ms: ttl_100ms × 100}` 处理，看门狗同样不超过 500 毫秒 |
| 接受 0x1ABCDE02 且 `motor_action=0x02` | 只按 `VehicleMotion` 处理，动力必须已经解锁 |
| 看门狗到期 | 油门和转向归零，`SpeedPct` 变为 0，`MotorArmed` 不变 |
| 接受 `ActuatorAction` 且 `mode` 为 `ALARM` | `SafetyHold=true`，`MotorArmed=false`，输出归零，`ActuatorMode=ALARM` |
| 接受 `ActuatorAction` 且 `mode` 为 `IDLE`、`LOAD` 或 `DUMP` | `SafetyHold=false`，`ActuatorMode` 取该模式 |
| `SafetyHold=true` 时收到 `VehicleMotion` 或 `CarEnable{armed:true}` | MQTT 回 `result_code=2`；CAN 的 0x1ABCDE02 整帧丢弃。解除联锁只能靠把 `mode` 切出 `ALARM` |

`SafetyHold` 进入时切断动力，退出后动力仍保持锁定。上表的普通解除和 `CarEnable{armed:true}` 适用于独立固件。启用[受控驾驶](issue-80-drive-handoff.md)时，普通 MQTT 和 CAN 均不能退出安全联锁。安全员确认风险消除后使用 `clear_hold`，驾驶员需重新请领并解锁。任务恢复另见 [7](#7-调度任务与安全状态机)。

**受控台架声光测试（#112）**。平板「声光测试」下发 `ActuatorAction{"mode":"IDLE","alarm":true}`。受控 STM32 在空闲、无联锁、动力锁定时接受，其他状态返回 2。测试时五对灯常亮，蜂鸣器按原节奏鸣响，`SafetyHold=false`，禁止解锁。CAN 对应的 IDLE + 鸣响组合遵循相同规则。新的 `ALARM` 抢占测试并触发安全联锁。旧受控固件的 IDLE + 鸣响仅请求蜂鸣，部署时先更新固件。

平板「解除告警」先发送 `ActuatorAction{"mode":"IDLE","alarm":false}`，收到匹配的成功回执后再发 `BuzzerControl{"enabled":false}`。第一步被拒绝或未确认就停止，第二步异常单独显示。用新影子核对 `ActuatorMode=IDLE`、`SafetyHold=false` 以及三个蜂鸣器字段均为 false。单独「关闭蜂鸣器」仍只撤销手动请求。

`ActuatorAction` 的两个参数各自独立：

| `mode` | 装卸灯 | `SafetyHold` | 氛围灯 |
| --- | --- | --- | --- |
| `IDLE` | 灭 | 清除 | 不变 |
| `LOAD` | 亮 | 清除 | 不变 |
| `DUMP` | 亮 | 清除 | 不变 |
| `ALARM` | 灭 | 置位 | `alarm=true` 时五对灯全亮常亮并暂停流水，`alarm=false` 或退出 `ALARM` 时恢复之前的开关和进度 |

`alarm` 设置执行器的蜂鸣器鸣响请求。手动请求和告警请求各自决定是否启用鸣响，节奏为响 200 ms、停 300 ms，循环。告警请求优先，手动关闭后告警可继续鸣响，直到通过现有流程解除告警。

### 4.2 边缘自治默认参数

固件常量的 v0.2 默认值。要改默认值先改这里，宿主机测试和孪生服务的 mock 都按这张表取值。

| 参数 | 默认值 | 规则 |
| --- | --- | --- |
| 运动看门狗 | 500 ms | 自最近一条被接受的运动指令起算，到期归零 |
| 前照灯开灯阈值 | 30% | `auto_headlight=true` 且 `LightPct` 不高于 30 时点亮前照灯 |
| 前照灯关灯阈值 | 40% | `LightPct` 不低于 40 时熄灭。两个阈值之间的回差防止临界闪烁 |
| 风扇起转温度 | 30.0 °C | `auto_fan=true` 且 `Temp` 不高于 30.0 时 `FanPct=0` |
| 风扇满速温度 | 45.0 °C | `Temp` 达到 45.0 时 `FanPct=100`；两档之间线性：`FanPct = round(100 × (Temp − 30.0) / 15.0)` |
| 属性上报周期 | 1000 ms | 见 [2.2](#22-上报属性) |
| DHT11 采样周期 | 2000 ms | 校验失败时保持上一次有效值 |
| 蜂鸣器脉冲 | 200 ms 响 / 300 ms 停 | 见 [4.1](#41-安全锁运动看门狗与-safetyhold) |
| 默认策略 | 三项全开，限速 100% | `{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100}` |

`auto_headlight` 或 `auto_fan` 关闭时，对应的前照灯和风扇保持当时的输出不再变化。云联动灯在 IoTDA 订阅成功后点亮，断开后熄灭。

### 4.3 功能灯位掩码 LampMask

五路灯都是低电平点亮的普通 GPIO，互不依赖。`LampMask` 的第 n 位为 1 表示对应灯亮。

| 位 | 掩码值 | 灯 | 引脚 | 点亮条件 |
| --- | --- | --- | --- | --- |
| bit0 | 1 | 前照灯 HEADLIGHT | PA5 | 见 [4.2](#42-边缘自治默认参数) 的光照规则 |
| bit1 | 2 | 锁定灯 LOCK | PC5 | `MotorArmed=false` |
| bit2 | 4 | 装卸灯 LOAD | PB1 | `ActuatorMode` 为 `LOAD` 或 `DUMP` |
| bit3 | 8 | 风冷灯 FAN | PB2 | `FanPct` 大于 0 |
| bit4 | 16 | 云联动灯 CLOUD | PF11 | IoTDA 命令主题订阅成功 |

`LampMask=2` 表示只有锁定灯亮。氛围灯是另一组灯，由 `AmbientOn` 表示，不计入掩码。

### 4.4 油门与转向的符号

`throttle`、`SpeedPct` 的正方向是前进，`steer` 的正方向是右转。处理分三步：先把 `throttle` 的绝对值裁剪到 `speed_limit_pct`，结果就是属性里的 `SpeedPct`；再做差速混控，左轮等于 `SpeedPct + steer`，右轮等于 `SpeedPct − steer`；最后左右轮各自的绝对值再裁剪到 `speed_limit_pct`，所以转向叠加上去也不会超过限速，`speed_limit_pct` 为 100 时就是各自裁剪到 -100..100。输出为 0 时两路 PWM 和四个方向脚全部为低。

## 5. 硬件接线与引脚映射

本节的依据是仓库里已有的接线资料：`docs/STM32F103ZE_引脚分配与PWM资源规划表.xlsx`（下称引脚分配表）、`docs/嵌入端STM32_GPIO引脚功能定义表_按功能分类.docx`（下称 GPIO 功能表，由课程固件源码逐行核对生成）、`docs/仿真资产/项目接线示例.json`（下称接线示例），以及 v0.1 实验固件源码和《STM32F103xC/D/E 数据手册》表 5。`tools/check_contract.py` 会解析前三份文件和 v0.1 固件源码，逐行核对 5.1 的表。

### 5.1 引脚分配表

“来源”列里的“三份资料”指本节开头列出的引脚分配表、GPIO 功能表和接线示例。某份资料把该脚记成已接线的，就列在“来源”里；记成“未使用”的不列。“固件源码”指 v0.1 的 `1-STM32/src` 已经在驱动这个脚。`tools/check_contract.py` 按这两条规则逐行核对。

| 功能 | 引脚 | 外设 / 模式 | 电平与说明 | 来源 |
| --- | --- | --- | --- | --- |
| TB6612 PWMA | PB6 | TIM4_CH1，复用推挽 | 左轮调速，20 kHz，占空比 0–100 | GPIO 功能表、接线示例 |
| TB6612 PWMB | PB7 | TIM4_CH2，复用推挽 | 右轮调速，同上 | GPIO 功能表、接线示例 |
| TB6612 AIN1 | PC0 | GPIO 推挽 | 左轮方向位 1 | GPIO 功能表、接线示例 |
| TB6612 AIN2 | PC1 | GPIO 推挽 | 左轮方向位 2 | GPIO 功能表、接线示例 |
| TB6612 BIN1 | PC3 | GPIO 推挽 | 右轮方向位 1 | GPIO 功能表、接线示例 |
| TB6612 BIN2 | PC4 | GPIO 推挽 | 右轮方向位 2 | GPIO 功能表、接线示例 |
| TB6612 STBY | PE2 | GPIO 推挽，可选 | 课程固件默认 `CAR_USE_STBY=0`，实物没有接 STBY；引脚分配表把它记为未使用，只推荐用它 | GPIO 功能表 |
| 风扇 PWM | PA0 | TIM2_CH1，复用推挽 | 风扇调速，20 kHz，占空比 0–100。WK_UP 按键已让给此脚 | 引脚分配表、GPIO 功能表 |
| 风扇方向 1 | PA6 | GPIO 推挽 | 风扇方向位 1。默认复用是 TIM3_CH1，这里不作 PWM | 引脚分配表、GPIO 功能表 |
| 风扇方向 2 | PA7 | GPIO 推挽 | 风扇方向位 2。默认复用是 TIM3_CH2，这里不作 PWM | 引脚分配表、GPIO 功能表 |
| 前照灯 | PA5 | GPIO 推挽 | 低电平点亮，`LampMask` bit0 | 三份资料 |
| 锁定灯 | PC5 | GPIO 推挽 | 低电平点亮，`LampMask` bit1 | 三份资料 |
| 装卸灯 | PB1 | GPIO 推挽 | 低电平点亮，`LampMask` bit2 | 三份资料 |
| 风冷灯 | PB2 | GPIO 推挽 | 低电平点亮，`LampMask` bit3 | 三份资料 |
| 云联动灯 | PF11 | GPIO 推挽 | 低电平点亮，`LampMask` bit4 | 三份资料 |
| 氛围灯 | PC2、PF0、PF12、PF1、PF15、PF2、PF14、PF3、PF13、PF4 | GPIO 推挽 | 五对灯按顺序两两成对（PC2 配 PF0，其余类推），低电平点亮，受 `AmbientOn` 控制，v0.1 已实现，配对表是 `ambient_light.cpp` 的 `kPairs` | 引脚分配表、GPIO 功能表、固件源码 |
| DHT11 | PG11 | 单总线 | 在推挽输出与上拉输入之间切换 | GPIO 功能表、接线示例 |
| 光敏 | PF8 | ADC3_IN6，模拟输入 | 12 位 ADC 采样值换算成 `LightPct` | 引脚分配表、GPIO 功能表 |
| 蜂鸣器 | PB8 | GPIO 推挽 | 有源蜂鸣器，高电平响。它是 TIM4_CH3 的默认脚，但不作 PWM | 引脚分配表、GPIO 功能表 |
| USART2 TX | PA2 | USART2_TX，复用推挽 | SU-03T UART1_RX，3.3V，9600 8N1 | 引脚分配表、GPIO 功能表、SU-03T 官方手册、串口测试导出 |
| USART2 RX | PA3 | USART2_RX，输入 | 与 SU-03T UART1_TX 相连，当前反馈链路不启用接收 | 引脚分配表、GPIO 功能表、SU-03T 官方手册 |
| CAN1 RX | PA11 | CAN_RX，上拉输入 | 500 kbit/s | 引脚分配表、GPIO 功能表、固件源码 |
| CAN1 TX | PA12 | CAN_TX，复用推挽 | 500 kbit/s | 引脚分配表、GPIO 功能表、固件源码 |
| ESP8266 复位 | PA4 | GPIO 推挽 | 低电平复位 | 引脚分配表、GPIO 功能表、固件源码 |
| USART3 TX | PB10 | USART3_TX，复用推挽 | 接板载 ESP8266，115200 8N1 | 引脚分配表、GPIO 功能表、固件源码 |
| USART3 RX | PB11 | USART3_RX，输入 | 接板载 ESP8266，115200 8N1 | 引脚分配表、GPIO 功能表、固件源码 |
| USART1 TX | PA9 | USART1_TX，复用推挽 | 调试串口，115200 8N1，输出启动信息和心跳 | 引脚分配表、GPIO 功能表、固件源码 |

### 5.2 定时器与复用约束

| 资源 | 约束 |
| --- | --- |
| TIM2 | 只有 CH1 的 PA0 用作风扇 PWM。CH3、CH4 的默认脚是 PA2、PA3，已经给了 USART2。TIM2 不能重映射：部分重映射会把 CH1 挪到 PA15，全重映射的 CH3、CH4 落在 PB10、PB11，与 USART3 冲突 |
| TIM3 | 默认通道脚 PA6、PA7、PB0、PB1 都当普通 GPIO 用（依次是风扇方向、风扇方向、LCD 背光、装卸灯），TIM3 只能作时基，不能开输出比较 |
| TIM4 | CH1 的 PB6 和 CH2 的 PB7 驱动左右轮，不重映射。重映射后四个通道落在 PD12–PD15，其中 PD14、PD15 已是 LCD 的 FSMC 数据线（引脚分配表），现有接线示例也走 PB6、PB7。CH3 的默认脚 PB8 是蜂鸣器，不用 PWM |
| USART2 | PA2 同时是 TIM2_CH3，PA3 同时是 TIM2_CH4，这两个脚只作串口 |
| PB6、PB7 | 战舰板上这两脚可能挂着 24C02 的 I2C 上拉（GPIO 功能表的 PWMA、PWMB 两行，PB7 与 I2C_SDA 上拉冲突，待对原理图确认）。推挽 PWM 不受影响，但固件不要访问 I2C EEPROM；上电先把两路 PWM 置 0，否则复位瞬间电机可能抽动 |
| PA0 | 原本是 WK_UP 按键，课程固件用 `KEY_WKUP_EN=0` 禁用了按键，整脚给风扇 |
| PC13、PC14、PC15 | 驱动能力弱或接了 RTC 晶振，不使用 |
| SysTick | HAL 时基 |

课程固件跑在 72 MHz，20 kHz PWM 的参数是 72 MHz ÷ 36 ÷ 100。v0.1 实验固件用 8 MHz 外部晶振直接作系统时钟。v0.2 沿用这组 PWM 参数就要先把系统时钟升到 72 MHz，并按 [3.1](#31-总线参数与帧格式) 同步调整 CAN 分频。

### 5.3 与既有资料不一致的处理

| 不一致 | 处理 |
| --- | --- |
| 物料清单 `docs/物料/光色传感/README.txt` 记的是 APDS‑9960，是 I2C 光色传感模块；引脚分配表和 GPIO 功能表里的光敏都是 PF8 上的 ADC3_IN6 光敏电阻，#6 也按 ADC3 采集 | 采用 PF8 / ADC3_IN6。APDS‑9960 走 I2C，需要另外的引脚和驱动，v0.2 不接。实物上若只有 APDS‑9960，要回到本节修订 `LightPct` 的来源 |
| 课堂笔记 `notes/第二课_接线与上云_要点.md` 把小车 PWM 和方向记成"PP6、PP7、PC6、PC7"，笔记自己注明是转写不清 | 以三份资料和课程源码为准：PB6、PB7 是 PWM，PC0、PC1、PC3、PC4 是方向。PC6、PC7 是空闲的 TIM8 通道脚，按笔记接线电机不会转。笔记里已加勘误 |
| Issue #6 曾把 SU-03T 称作 ASR02，并按 115200 初始化 | 仓库的 SU-03T 串口测试导出配置是 9600 8N1。实验版通过 USART2 PA2/PA3 接入，应用层只发送平台配置的反馈消息，不通过语音板执行车辆控制 |
| 引脚分配表把 PG2~PG11 整段记为"未使用"，而同一份表又按 `dht11` 模块核对过 | GPIO 功能表和接线示例都明确 PG11 接 DHT11，采用 PG11 |
| GPIO 功能表把 PB9（TIM4_CH4）列为右轮 PWM 的备选，理由是 PB7 与 24C02 的 I2C_SDA 上拉有冲突 | 采用 PB7（TIM4_CH2）：接线示例的 P2.3 和课程固件的默认值都是 PB7。实物上若 PB7 确有干扰，换 PB9 要同时改定时器通道，先回到本节修订再动固件 |
| #6 写"PA0/PA6/PA7（TIM2 PWM + 互补方向脚）" | 数据手册表 5 里只有 PA0 是 TIM2_CH1；PA6、PA7 的默认复用是 TIM3_CH1、TIM3_CH2，这里只当普通 GPIO 方向脚，不要给它们配置 TIM2 通道 |
| #6 写"PF8 光敏传感（ADC3）" | 与数据手册一致，PF8 就是 ADC3_IN6。该脚同时是 FSMC_NIOWR，v0.2 不用 FSMC 时序 |
| 课堂转写 `records/第三课.txt` 1:37:52 提到一辆小车"被拆坏了" | 课堂轶事，不代表当前硬件。原始转写不改，索引 `records/README.txt` 已标注 |

### 5.4 SU-03T 车辆执行反馈

STM32 USART2 与 SU-03T UART1 使用 9600 8N1，PA2 TX 接 UART1_RX，PA3 RX 接 UART1_TX。无参数反馈帧为 `AA 55 <message_no> 55 AA`，其中 `message_no` 按 `docs/语音板开发SU03T/智慧矿卡车载命令结果反馈.json` 的 UART 输入动作配置。

| `message_no` | 车端含义 |
| --- | --- |
| 1–2 | 动力锁定 / 解锁成功 |
| 3–4 | 氛围灯开启 / 关闭成功 |
| 5–7 | 开始装料 / 开始卸料 / 停止装卸 |
| 8 | 车辆策略已更新 |
| 9–10 | 蜂鸣器开启 / 关闭成功 |
| 11 | 控制权操作成功 |
| 12 | 命令被拒绝或参数无效 |
| 13–14 | 本地安全联锁进入 / 解除 |

STM32 只对已进入命令执行入口的结果和本地安全状态发声。联网等待、IoTDA 超时和实时车况查询不由 SU-03T 侧推断。成功的连续运动心跳不逐条播报，避免语音队列被控制刷新占满。UART 发送是非阻塞且有界的，语音板不回 ACK，也不参与车辆安全状态机。

## 6. 孪生服务 REST API

### 6.1 通用约定

- 根地址是 `http://主机:端口`，默认端口 8000，所有路径都在 `/api/v1` 之下。Vue 开发服务器把 `/api` 代理到孪生服务，页面保持同源。Android 持久化的 `TWIN_SERVER_URL` 保存根地址（不带路径），例如 `http://192.168.1.20:8000`。
- 请求和响应都是 `application/json; charset=utf-8`，时间格式见文首约定。
- 所有非 2xx 响应都用 [11](#11-错误码表) 的错误包络，包括请求体校验失败（HTTP 400，`VALIDATION_ERROR`）。FastAPI 默认的 422 响应要改成这个格式。
- 路径里的 `{truck_id}` 取 `DEMO-01` 或 `SIM-02`，见 [12](#12-车号与设备映射)；`{task_id}` 是服务端生成的字符串，客户端只当不透明标识。
- mock 和 live 两种模式的端点、字段和状态码完全相同，差别只在遥测从哪来、命令是否真的到达实车。`mode` 字段出现在 `health` 和 `fleet` 的响应里。
- 普通接口仅在本机或可信局域网内使用，401 和 403 来自 IoTDA 上游。实车驾控接口另行校验 HTTPS 和操作员身份，见 [11](#11-错误码表)。

Vue 开放矿区的模拟告警、场景围栏请求，以及携带 `mock_dwell_s` 的 Mock 联演派单，附带请求头 `X-SmartMine-Expected-Mode: mock`。孪生服务校验其值等于当前模式，模式不匹配时在记录事件、派单或下发命令前返回 `409 CONFLICT`，`error.details` 包含 `expected_mode` 和 `actual_mode`。请求头可选；携带 `mock_dwell_s` 时，只有 Mock 模式的 DEMO-01 HAUL 任务接受该字段，live 模式或参数不符时不会创建任务。现有车机、现场事件和普通派单客户端可继续使用原请求。

### 6.2 端点清单

| 方法 | 路径 | 用途 | 调用方 |
| --- | --- | --- | --- |
| GET | `/api/v1/health` | 服务健康与运行模式 | Vue、Android |
| POST | `/api/v1/trucks/{truck_id}/heartbeat` | 车机心跳，带回当前任务 | Android |
| POST | `/api/v1/trucks/{truck_id}/events` | 上报 AI 检测事件 | Android |
| GET | `/api/v1/trucks/{truck_id}/events` | 告警时间轴 | Vue |
| POST | `/api/v1/trucks/{truck_id}/geofence-events` | 上报围栏进出 | Vue |
| POST | `/api/v1/trucks/{truck_id}/camera-links` | 双路虚拟镜头关联（占位） | Vue |
| GET | `/api/v1/trucks/{truck_id}/telemetry` | 遥测历史 | Vue、Android |
| GET | `/api/v1/fleet` | 车队快照 | Vue、Android |
| POST | `/api/v1/tasks` | 派车 | Vue |
| GET | `/api/v1/tasks` | 任务列表 | Vue |
| GET | `/api/v1/tasks/{task_id}` | 任务查询 | Vue、Android |
| POST | `/api/v1/tasks/{task_id}/reset` | 复位到 IDLE | Vue |
| POST | `/api/v1/tasks/{task_id}/release` | 解除 SAFETY_HOLD | Vue |
| POST | `/api/v1/control-proxy` | 代理下发 SmartCockpit 命令 | Vue |
| WS | `/api/v1/ws` | 车队与告警广播 | Vue、Android |

车队快照里的车辆对象和任务对象在多个端点复用，字段分别见 [6.9](#69-车队快照-get-apiv1fleet) 和 [7.1](#71-任务对象)。

### 6.3 健康检查 `GET /api/v1/health`

`status` 恒为 `ok`，能返回就说明服务在运行。`iotda_configured` 表示 live 模式需要的本机凭据是否已配置。

```json
{"status":"ok","mode":"mock","version":"0.2.0","started_at":"2026-12-26T11:50:00.000Z","server_time":"2026-12-26T12:00:01.000Z","iotda_configured":false}
```

live 模式且本机已配置 IoTDA 凭据时：

```json
{"status":"ok","mode":"live","version":"0.2.0","started_at":"2026-12-26T11:50:00.000Z","server_time":"2026-12-26T12:00:01.000Z","iotda_configured":true}
```

### 6.4 车机心跳 `POST /api/v1/trucks/{truck_id}/heartbeat`

Android 每 5 s 上报一次，服务端超过 15 s 没收到就把该车标记为车机离线。`scenario` 取 `ADAS`、`DMS`、`HELMET` 之一或 `null`，`frame_source` 取 `camera`（实时取流）、`sample`（测试图回放）、`twin`（孪生画面）或 `null`。`scene_mode` 取 `reality`、`twin` 或 `null`，`camera_facing` 取 `front`、`rear` 或 `null`，两者都是可选字段，分别表示当前 2×2 画面源选择的模式和摄像头朝向；旧客户端不发送时服务端按 `null` 保存。响应带回该车当前任务，车机用它刷新顶部横幅，不用另外轮询。

```json
{"ts":"2026-12-26T12:00:00.000Z","scenario":"HELMET","frame_source":"camera","scene_mode":"reality","camera_facing":"rear","app_version":"0.2.0","battery_pct":78}
```

```json
{"server_time":"2026-12-26T12:00:00.120Z","truck_id":"DEMO-01","task":{"task_id":"t-20261226-0007","truck_id":"DEMO-01","task_type":"HAUL","status":"LOADING","created_at":"2026-12-26T11:58:00.000Z","updated_at":"2026-12-26T12:00:00.000Z","held_from":null,"duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T11:58:00.000Z","event":"dispatch"},{"status":"LOADING","at":"2026-12-26T12:00:00.000Z","event":"enter LOAD_ZONE"}]}}
```

响应中的 `task` 与 [7.1](#71-任务对象) 的任务对象一致，包含可选字段 `dwell_s` 和 `dwell_until`；上面的历史样例为便于阅读只保留了原有字段。

没有任务时 `task` 为 `null`：

```json
{"server_time":"2026-12-26T12:00:05.120Z","truck_id":"DEMO-01","task":null}
```

### 6.5 AI 检测事件上报 `POST /api/v1/trucks/{truck_id}/events`

请求体是 [9](#9-ai-检测事件-detectionevent) 的 `DetectionEvent`，字段定义和防抖语义在那里。

```json
{"event_id":"3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d","truck_id":"DEMO-01","scenario":"HELMET","event_type":"NO_HELMET","severity":"CRITICAL","label":"head","confidence":0.87,"distance_m":null,"bbox":[0.41,0.22,0.58,0.61],"frame_source":"camera","frame_id":"road-000173","occurred_at":"2026-12-26T12:03:10.123Z","debounce":{"confirm_frames":3,"cooldown_ms":3000,"suppressed_count":2}}
```

首次受理返回 202。`commands` 是服务端为这次事件下发的车端命令及其结果，`status` 取 `applied`（mock 已作用到模拟车辆）、`confirmed`（设备回执 0）、`rejected`（设备回执非 0，带 `result_code`）或 `failed`（离线、超时或上游错误，带 `error_code`）。命令失败不回滚任务状态。下面几条响应对应第 9 节的四个事件。不论该车任务在什么状态，锁死与告警两条命令都会下发；只有任务处于运行态时才进入 `SAFETY_HOLD`。

```json
{"accepted":true,"event_id":"3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d","task_status":"SAFETY_HOLD","commands":[{"command_name":"CarEnable","paras":{"armed":false},"status":"confirmed","result_code":0},{"command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true},"status":"confirmed","result_code":0}]}
```

12:06:00 设备离线时收到一条 `HIGH` 事件，任务照样进入 `SAFETY_HOLD`，命令结果如实记录失败：

```json
{"accepted":true,"event_id":"9d81c4a2-1f3e-4b7a-8c55-2e9f1d7a6b30","task_status":"SAFETY_HOLD","commands":[{"command_name":"CarEnable","paras":{"armed":false},"status":"failed","error_code":"VEHICLE_OFFLINE"},{"command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true},"status":"failed","error_code":"VEHICLE_OFFLINE"}]}
```

12:07:10 任务已经在 `SAFETY_HOLD` 时又收到一条事件（驾驶员玩手机，`CRITICAL`），任务和 `held_from` 都不变，锁死与告警照发：

```json
{"accepted":true,"event_id":"c0a71b5e-2d9f-4c36-a8e4-6b1f3d9e2c77","task_status":"SAFETY_HOLD","commands":[{"command_name":"CarEnable","paras":{"armed":false},"status":"confirmed","result_code":0},{"command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true},"status":"confirmed","result_code":0}]}
```

12:01:50 该车没有运行态任务（`t-20261226-0007` 已 `COMPLETED`）时收到一条 `HIGH` 事件，任务不变，命令照样下发；该车根本没有任务时 `task_status` 为 `null`：

```json
{"accepted":true,"event_id":"e5b8d2c4-6a1f-4b7e-9c0d-2f4a6b8d0e13","task_status":"COMPLETED","commands":[{"command_name":"CarEnable","paras":{"armed":false},"status":"confirmed","result_code":0},{"command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true},"status":"confirmed","result_code":0}]}
```

同一个 `event_id` 重复上报返回 200 和第一次的结果，不再次触发联锁。`scenario` 与 `event_type` 不配对、`NO_HELMET` 的 `severity` 不是 `CRITICAL`、枚举值非法，都返回 400。

孪生画面（#13）的事件同样走这个接口，新增可选字段 `scene_mode` 与 `camera_facing` 标识 2×2 画面源选择；`frame_source` 新增枚举值 `twin`：

```json
{"event_id":"7d9c1b6a-4f2e-4a8d-9c3b-5e1f0a2b4c6d","truck_id":"DEMO-01","scenario":"DMS","event_type":"DMS_DRIVER_ALERT","severity":"CRITICAL","label":"Phone","confidence":0.9,"distance_m":null,"bbox":[0.52,0.40,0.68,0.66],"frame_source":"twin","scene_mode":"twin","camera_facing":"front","frame_id":"twin/cab-000015","occurred_at":"2026-12-26T12:08:20.000Z","debounce":{"confirm_frames":5,"cooldown_ms":4000,"suppressed_count":0}}
```

### 6.6 围栏事件上报 `POST /api/v1/trucks/{truck_id}/geofence-events`

Vue 判定车辆进入或离开围栏后上报，服务端按 [8](#8-电子围栏与命中策略) 处理。`zones` 是服务端记录的该车当前所在的全部围栏，按进入的先后排列：`enter` 把围栏加进去，`exit` 移出去。重复的 `enter` 或没有对应 `enter` 的 `exit` 被忽略，返回 200，`commands` 为空数组。`position` 是矿区场景的米制坐标，可省略。

`commands` 按先策略、后执行器的顺序排列：进出矿洞暗区、坡道限速区时，服务端按 [8](#8-电子围栏与命中策略) 改写该车当前策略里的一项，和上一次下发的不同才下发一条 `EdgePolicy`；任务状态因这次进出而变化时，再下发对应的 `ActuatorAction`。停留计时由服务端执行：进入装卸位后，车仍在里面且停留满该任务的 `dwell_s`，任务就推进并下发 `ActuatorAction{mode:"IDLE",alarm:false}`，这一条不随围栏响应返回，大屏通过 WebSocket 的 `task.update` 得知。默认任务 `dwell_s=3`，期限从上报的 `at` 起算；显式 `mock_dwell_s` 的 Mock 联演任务 `dwell_s` 为 3 或 15，期限从服务收到 enter 的服务器时刻起算，客户端 `at` 仍保留在 history 中供对照。进入时写入 `dwell_until`，重复 enter 不改变期限；提前离开、联锁、复位或完成时清空。

下面是 `DEMO-01` 一次运石任务的连续上报，起点是任务刚派发（`TO_LOAD`），车不在任何围栏里。车辆的基础策略默认全开、限速 100（见 [4.2](#42-边缘自治默认参数)），自动前照灯本来就是开的。为了看出矿洞暗区进出时的恢复，这段样例假设调度员事先通过 [6.14](#614-控制代理-post-apiv1control-proxy) 下发过下面这条命令，把自动前照灯关掉了：

```json
{"truck_id":"DEMO-01","service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":false,"auto_fan":true,"speed_limit_pct":100}}
```

`status` 写的是 mock 模式的 `applied`，live 模式的取值见 [6.5](#65-ai-检测事件上报-post-apiv1truckstruck_idevents)。

驶入矿洞暗区，自动前照灯被打开：

```json
{"zone":"DARK_ZONE","event":"enter","at":"2026-12-26T12:00:00.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":["DARK_ZONE"],"task_status":"TO_LOAD","commands":[{"command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100},"status":"applied","result_code":0}]}
```

驶入坡道限速区（暗区还没出去），限速到 40%：

```json
{"zone":"RAMP_ZONE","event":"enter","at":"2026-12-26T12:00:10.000Z","position":{"x":12.5,"y":0.0,"z":-30.0}}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":["DARK_ZONE","RAMP_ZONE"],"task_status":"TO_LOAD","commands":[{"command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":40},"status":"applied","result_code":0}]}
```

驶出坡道，限速恢复：

```json
{"zone":"RAMP_ZONE","event":"exit","at":"2026-12-26T12:00:20.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":["DARK_ZONE"],"task_status":"TO_LOAD","commands":[{"command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100},"status":"applied","result_code":0}]}
```

驶出矿洞暗区，自动前照灯恢复成进入前调度员设置的关闭状态：

```json
{"zone":"DARK_ZONE","event":"exit","at":"2026-12-26T12:00:25.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":[],"task_status":"TO_LOAD","commands":[{"command_name":"EdgePolicy","paras":{"auto_headlight":false,"auto_fan":true,"speed_limit_pct":100},"status":"applied","result_code":0}]}
```

重复上报一次“离开矿洞暗区”，车已经不在里面，这条被忽略：

```json
{"zone":"DARK_ZONE","event":"exit","at":"2026-12-26T12:00:26.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":[],"task_status":"TO_LOAD","commands":[]}
```

第一次驶入装料位，开始装料：

```json
{"zone":"LOAD_ZONE","event":"enter","at":"2026-12-26T12:00:30.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":["LOAD_ZONE"],"task_status":"LOADING","commands":[{"command_name":"ActuatorAction","paras":{"mode":"LOAD","alarm":false},"status":"applied","result_code":0}]}
```

2 s 后就倒出装料位，未满 3 s，任务退回 `TO_LOAD`，装料停止：
```json
{"zone":"LOAD_ZONE","event":"exit","at":"2026-12-26T12:00:32.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":[],"task_status":"TO_LOAD","commands":[{"command_name":"ActuatorAction","paras":{"mode":"IDLE","alarm":false},"status":"applied","result_code":0}]}
```

重新驶入装料位：

```json
{"zone":"LOAD_ZONE","event":"enter","at":"2026-12-26T12:00:40.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":["LOAD_ZONE"],"task_status":"LOADING","commands":[{"command_name":"ActuatorAction","paras":{"mode":"LOAD","alarm":false},"status":"applied","result_code":0}]}
```

12:00:43 停留满 3 s，任务推进到 `HAULING`，那一刻已下发 `ActuatorAction{mode:"IDLE",alarm:false}` 并通过 WebSocket 的 `task.update` 通知大屏；12:00:45 驶出装料位时没有新的命令：
```json
{"zone":"LOAD_ZONE","event":"exit","at":"2026-12-26T12:00:45.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":[],"task_status":"HAULING","commands":[]}
```

驶入卸料位，开始卸料：

```json
{"zone":"DUMP_ZONE","event":"enter","at":"2026-12-26T12:01:30.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":["DUMP_ZONE"],"task_status":"DUMPING","commands":[{"command_name":"ActuatorAction","paras":{"mode":"DUMP","alarm":false},"status":"applied","result_code":0}]}
```

12:01:33 停留满 3 s，任务进入 `COMPLETED`；12:01:40 驶出卸料位：
```json
{"zone":"DUMP_ZONE","event":"exit","at":"2026-12-26T12:01:40.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":[],"task_status":"COMPLETED","commands":[]}
```
### 6.7 双路虚拟镜头关联占位 `POST /api/v1/trucks/{truck_id}/camera-links`

v0.2 只在 Vue 与 Android 之间关联"同一辆车的驾驶舱与前方道路两路画面"的帧标识，不传输画面。服务端保存每辆车最新的一条关联，并通过 WebSocket 的 `camera.link` 转发。Android 上报检测事件时可以把 `road_frame_id` 填进 `frame_id`。Android 驾驶视觉页的 2×2 画面源选择用 `camera_facing=front` 对应驾驶舱（CAB），`rear` 对应前方道路（ROAD）；孪生画面的 `frame_id` 为 `twin/<lane>-<序号>`，`frame_source` 为 `twin`。

```json
{"cab_frame_id":"cab-000173","road_frame_id":"road-000173","captured_at":"2026-12-26T12:03:10.000Z"}
```

```json
{"status":"ACCEPTED","truck_id":"DEMO-01","cab_frame_id":"cab-000173","road_frame_id":"road-000173","captured_at":"2026-12-26T12:03:10.000Z"}
```

### 6.8 遥测历史 `GET /api/v1/trucks/{truck_id}/telemetry`

每辆车保留最近 600 个采样（1 Hz 下约 10 分钟）。`limit` 默认 60、最大 600，`before` 取早于该时间的记录。`samples` 按时间升序，最新的在最后。`values` 的键就是 [2.2](#22-上报属性) 的属性名，原样透传。`source` 取 `iotda_shadow` 或 `sim`。被采纳的 live 影子以服务端观测时间记录 `ts`；无设备时间时 `reported_at` 为 `null`。相同或回拨的设备时间、查询失败、以及无法判定为新观测的影子均不追加历史。无设备时间时可记录首个可信观测；之后须有更高的影子版本及不同的上报属性（版本变化本身也可能是期望值更新）。版本回退或缺失不能证明新观测；待设备时间再次严格前进才重建基线。

```json
{"truck_id":"DEMO-01","interval_ms":1000,"samples":[{"ts":"2026-12-26T11:59:59.000Z","reported_at":"2026-12-26T11:59:58.000Z","source":"iotda_shadow","values":{"Temp":23.4,"Humi":56,"LightPct":62,"AmbientOn":true,"MotorArmed":false,"SpeedPct":0,"FanPct":0,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":2,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false}},{"ts":"2026-12-26T12:00:00.000Z","reported_at":"2026-12-26T11:59:59.000Z","source":"iotda_shadow","values":{"Temp":23.4,"Humi":56,"LightPct":18,"AmbientOn":true,"MotorArmed":true,"SpeedPct":40,"FanPct":0,"ActuatorMode":"LOAD","SafetyHold":false,"LampMask":21,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false}}]}
```

### 6.9 车队快照 `GET /api/v1/fleet`

`telemetry` 是属性名的原样透传。`telemetry_source` 说明数据来源和时间：`observed_at` 是服务端最近一次采纳观测的时间，`reported_at` 是设备上报时间（live 模式来自影子的 `event_time`，没有时为 `null`），`age_ms` 是两者之差。命令确认可更新相应展示值，但不更新这两个时间，也不追加历史。已确认的状态只有设备时间晚于最近已采纳的设备时间和确认时刻时才让位；无设备时间的上报即使满足历史采样条件，也不能推翻已确认的联锁或动力许可。重新确认使能后，生效油门仍使用新影子里的 `SpeedPct`，不采用运动命令的回显油门。`kind` 为 `real` 表示实车映射，`sim` 表示仿真车辆。

```json
{"server_time":"2026-12-26T12:00:01.000Z","mode":"mock","trucks":[{"truck_id":"DEMO-01","kind":"real","device_id":"1a2b3c4d5e_truck-02-board-01","online":true,"telemetry":{"Temp":23.4,"Humi":56,"LightPct":18,"AmbientOn":true,"MotorArmed":true,"SpeedPct":40,"FanPct":0,"ActuatorMode":"LOAD","SafetyHold":false,"LampMask":21,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false},"telemetry_source":{"kind":"sim","observed_at":"2026-12-26T12:00:01.000Z","reported_at":null,"age_ms":0},"policy":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100},"zones":["DARK_ZONE","LOAD_ZONE"],"tablet":{"online":true,"last_heartbeat_at":"2026-12-26T12:00:00.500Z","scenario":"HELMET","frame_source":"camera"},"task":{"task_id":"t-20261226-0007","truck_id":"DEMO-01","task_type":"HAUL","status":"LOADING","created_at":"2026-12-26T11:58:00.000Z","updated_at":"2026-12-26T12:00:00.000Z","held_from":null,"duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T11:58:00.000Z","event":"dispatch"},{"status":"LOADING","at":"2026-12-26T12:00:00.000Z","event":"enter LOAD_ZONE"}]},"last_alert":null},{"truck_id":"SIM-02","kind":"sim","device_id":null,"online":true,"telemetry":{"Temp":32.0,"Humi":49,"LightPct":88,"AmbientOn":false,"MotorArmed":true,"SpeedPct":-40,"FanPct":13,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":8,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false},"telemetry_source":{"kind":"sim","observed_at":"2026-12-26T12:00:01.000Z","reported_at":"2026-12-26T12:00:01.000Z","age_ms":0},"policy":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100},"zones":[],"tablet":{"online":false,"last_heartbeat_at":null,"scenario":null,"frame_source":null},"task":{"task_id":"t-20261226-0006","truck_id":"SIM-02","task_type":"HAUL","status":"HAULING","created_at":"2026-12-26T11:57:00.000Z","updated_at":"2026-12-26T11:57:05.000Z","held_from":null,"duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T11:57:00.000Z","event":"auto dispatch"},{"status":"LOADING","at":"2026-12-26T11:57:02.000Z","event":"sim enter LOAD_ZONE"},{"status":"HAULING","at":"2026-12-26T11:57:05.000Z","event":"sim loading done"}]},"last_alert":null}]}
```

live 模式下 DEMO-01 的 `telemetry_source` 是：

```json
{"kind":"iotda_shadow","observed_at":"2026-12-26T12:00:01.000Z","reported_at":"2026-12-26T12:00:00.000Z","age_ms":1000}
```

### 6.10 派发任务 `POST /api/v1/tasks`

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `truck_id` | string | 是 | `DEMO-01` 或 `SIM-02` |
| `task_type` | enum | 是 | `HAUL` 运石，走完整循环；`INSPECT` 巡检，直接进入巡航 |
| `duration_s` | int | 否 | 仅 `INSPECT` 使用，巡检时长，10..3600，默认 60 |
| `mock_dwell_s` | int | 否 | 仅 Mock、`DEMO-01`、`HAUL` 使用，只能是整数 3 或 15；显式传入时停留下限从服务收到 enter 的时刻计时 |

派车不会解锁动力，也不会向车端下发命令。该车已有未结束的任务（含 `SAFETY_HOLD`）时返回 409 `CONFLICT`。`mock_dwell_s` 省略时保持原有 3 s 和场景时间语义；显式传入时必须同时携带 `X-SmartMine-Expected-Mode: mock`，否则返回 409。布尔值、3/15 之外的值、巡检任务、非 DEMO-01 车辆返回 400 `VALIDATION_ERROR`；live 模式误传该字段或车辆已有活跃任务返回 409 `CONFLICT`，且不会创建任务或下发设备命令。

```json
{"truck_id":"DEMO-01","task_type":"HAUL"}
```

```json
{"task_id":"t-20261226-0007","truck_id":"DEMO-01","task_type":"HAUL","status":"TO_LOAD","created_at":"2026-12-26T11:58:00.000Z","updated_at":"2026-12-26T11:58:00.000Z","held_from":null,"duration_s":null,"dwell_s":3,"dwell_until":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T11:58:00.000Z","event":"dispatch"}]}
```

```json
{"truck_id":"DEMO-01","task_type":"INSPECT","duration_s":60}
```

```json
{"task_id":"t-20261226-0009","truck_id":"DEMO-01","task_type":"INSPECT","status":"HAULING","created_at":"2026-12-26T12:10:00.000Z","updated_at":"2026-12-26T12:10:00.000Z","held_from":null,"duration_s":60,"dwell_s":null,"dwell_until":null,"history":[{"status":"HAULING","at":"2026-12-26T12:10:00.000Z","event":"dispatch"}]}
```

巡检任务不响应装料位和卸料位的进出，`duration_s` 到时进入 `COMPLETED`。

派发时 `dwell_s` 为停留时长（HAUL 普通任务为 3，显式 Mock 联演为 3 或 15；INSPECT 为 `null`），`dwell_until` 为 `null`。进入装卸位开始计时后，`dwell_until` 为该次停留的 UTC 毫秒截止时刻；离开、联锁、复位或完成后恢复 `null`。例如显式 15 秒任务在 `12:00:00.000Z` 收到 enter 时，`dwell_until` 为 `12:00:15.000Z`。

### 6.11 任务列表与查询 `GET /api/v1/tasks`、`GET /api/v1/tasks/{task_id}`

列表可用 `?truck_id=` 过滤，按创建时间从新到旧。

```json
{"tasks":[{"task_id":"t-20261226-0008","truck_id":"DEMO-01","task_type":"HAUL","status":"SAFETY_HOLD","created_at":"2026-12-26T12:02:00.000Z","updated_at":"2026-12-26T12:03:10.000Z","held_from":"HAULING","duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T12:02:00.000Z","event":"dispatch"},{"status":"LOADING","at":"2026-12-26T12:02:20.000Z","event":"enter LOAD_ZONE"},{"status":"HAULING","at":"2026-12-26T12:02:23.000Z","event":"loading done"},{"status":"SAFETY_HOLD","at":"2026-12-26T12:03:10.000Z","event":"DetectionEvent 3f2a9c1e CRITICAL"}]},{"task_id":"t-20261226-0007","truck_id":"DEMO-01","task_type":"HAUL","status":"COMPLETED","created_at":"2026-12-26T11:58:00.000Z","updated_at":"2026-12-26T12:01:33.000Z","held_from":null,"duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T11:58:00.000Z","event":"dispatch"},{"status":"LOADING","at":"2026-12-26T12:00:00.000Z","event":"enter LOAD_ZONE"},{"status":"HAULING","at":"2026-12-26T12:00:03.000Z","event":"loading done"},{"status":"DUMPING","at":"2026-12-26T12:01:30.000Z","event":"enter DUMP_ZONE"},{"status":"COMPLETED","at":"2026-12-26T12:01:33.000Z","event":"dumping done"}]}]}
```

```json
{"task_id":"t-20261226-0007","truck_id":"DEMO-01","task_type":"HAUL","status":"DUMPING","created_at":"2026-12-26T11:58:00.000Z","updated_at":"2026-12-26T12:01:30.000Z","held_from":null,"duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T11:58:00.000Z","event":"dispatch"},{"status":"LOADING","at":"2026-12-26T12:00:00.000Z","event":"enter LOAD_ZONE"},{"status":"HAULING","at":"2026-12-26T12:00:03.000Z","event":"loading done"},{"status":"DUMPING","at":"2026-12-26T12:01:30.000Z","event":"enter DUMP_ZONE"}]}
```

### 6.12 复位 `POST /api/v1/tasks/{task_id}/reset`

仅允许复位该车的当前任务。把任务置回 `IDLE`，向该车下发 `ActuatorAction{mode:"IDLE",alarm:false}` 清掉装卸灯和告警。历史任务或处于 `SAFETY_HOLD` 的任务均返回 409 `CONFLICT`，不下发命令；后者必须先安全解除。`operator` 可省略。

```json
{"operator":"dispatcher-01"}
```

```json
{"task_id":"t-20261226-0007","truck_id":"DEMO-01","task_type":"HAUL","status":"IDLE","created_at":"2026-12-26T11:58:00.000Z","updated_at":"2026-12-26T12:05:00.000Z","held_from":null,"duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T11:58:00.000Z","event":"dispatch"},{"status":"LOADING","at":"2026-12-26T12:00:00.000Z","event":"enter LOAD_ZONE"},{"status":"HAULING","at":"2026-12-26T12:00:03.000Z","event":"loading done"},{"status":"DUMPING","at":"2026-12-26T12:01:30.000Z","event":"enter DUMP_ZONE"},{"status":"COMPLETED","at":"2026-12-26T12:01:33.000Z","event":"dumping done"},{"status":"IDLE","at":"2026-12-26T12:05:00.000Z","event":"reset"}]}
```

### 6.13 安全解除 `POST /api/v1/tasks/{task_id}/release`

安全员确认后调用。先按当前围栏重算策略；如有变化，必须等 `EdgePolicy` 已确认。然后下发 `ActuatorAction{mode:"IDLE",alarm:false}` 解除车端联锁，收到符合 [2.3](#23-命令公共规则) 的设备确认回执（Mock 本地执行成功）后，任务才回到 `held_from` 记录的阶段，没有可恢复的阶段时回到 `IDLE`；不会重新解锁动力。回执未确认、设备拒绝或上游失败时，任务仍处于 `SAFETY_HOLD`，并返回 [第 11 节](#11-错误码表) 的对应错误。任务不在 `SAFETY_HOLD` 时返回 409 `CONFLICT`。

```json
{"operator":"safety-01","note":"已确认装卸区无人滞留"}
```

```json
{"task_id":"t-20261226-0008","truck_id":"DEMO-01","task_type":"HAUL","status":"HAULING","created_at":"2026-12-26T12:02:00.000Z","updated_at":"2026-12-26T12:04:00.000Z","held_from":null,"duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T12:02:00.000Z","event":"dispatch"},{"status":"LOADING","at":"2026-12-26T12:02:20.000Z","event":"enter LOAD_ZONE"},{"status":"HAULING","at":"2026-12-26T12:02:23.000Z","event":"loading done"},{"status":"SAFETY_HOLD","at":"2026-12-26T12:03:10.000Z","event":"DetectionEvent 3f2a9c1e CRITICAL"},{"status":"HAULING","at":"2026-12-26T12:04:00.000Z","event":"release"}]}
```

### 实车控制权交接（#80）

本机 HTTPS 台架可用 `GET /api/v1/health` 的可选布尔字段 `drive_pairing_enabled` 识别四位码登录，缺省关闭。按车读取 `drive-pin`、交换 `drive-pair` 的字段与错误、受控车辆的登录会话、X-Drive-Panel 窗口标识、角色、租约与时序、IoTDA 可选命令和属性、HTTP 接口、错误与回读见[实车控制权交接](issue-80-drive-handoff.md)。

### 6.14 控制代理 `POST /api/v1/control-proxy`

把一条 `SmartCockpit` 命令原样代理到实车。请求体的 `service_id`、`command_name`、`paras` 必须符合 [2.4](#24-ambientstrip)–[2.8](#28-edgepolicy)，否则 400。只有设备回执满足 [2.3](#23-命令公共规则) 的确认条件才返回 200；类型错误或回显不匹配返回 `502 IOTDA_ERROR`，不能据此判定设备未执行。`VehicleMotion` 的回显油门也不替换影子上报的 `SpeedPct`。

```json
{"truck_id":"DEMO-01","service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":300}}
```

```json
{"command_id":"b1224afb-e9f0-4916-8220-b6bab568e888","service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":300},"result_code":0,"response_paras":{"throttle":40,"steer":0,"duration_ms":300},"completed_at":"2026-12-26T12:00:00.250Z"}
```

mock 模式下 `command_id` 为 `null`，命令作用到模拟车辆：

```json
{"command_id":null,"service_id":"SmartCockpit","command_name":"VehicleMotion","paras":{"throttle":40,"steer":0,"duration_ms":300},"result_code":0,"response_paras":{"throttle":40,"steer":0,"duration_ms":300},"completed_at":"2026-12-26T12:00:00.050Z"}
```

响应的 `execution` 分别提供命令回执、车端回读和实物状态。对动力命令，命令完成后收到相符的属性采样时，`readback_status` 为 `confirmed`。回执时缺少新采样为 `pending`。运动回读核对油门输出方向，允许限速裁剪。短时运动收到固件成功回执后，如果采样显示动力已解锁且输出为零，记为 `motion_not_observed`。固件每秒上报一次属性，采样可能落在运动结束后。其余不符的读数记为 `mismatch`。停车核对输出归零，锁定核对动力关闭且输出归零。模拟车辆显示 `simulated`，实物动作需现场确认。

代理 `CarEnable{armed:false}` 时，如果该车任务正在运行，任务进入 `SAFETY_HOLD`。

## 7. 调度任务与安全状态机

### 7.1 任务对象

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `task_id` | string | 服务端生成，客户端只当不透明标识 |
| `truck_id` | string | 执行任务的车号 |
| `task_type` | enum | `HAUL` 或 `INSPECT` |
| `status` | enum | `IDLE`、`TO_LOAD`、`LOADING`、`HAULING`、`DUMPING`、`COMPLETED`、`SAFETY_HOLD` |
| `created_at`、`updated_at` | string | 创建时间、最近一次状态变化时间 |
| `held_from` | string 或 null | 处于 `SAFETY_HOLD` 时记录要恢复的阶段 |
| `duration_s` | int 或 null | 仅巡检任务 |
| `dwell_s` | int 或 null | HAUL 装卸停留时长：普通任务为 3，显式 Mock 联演为 3 或 15；INSPECT 为 null |
| `dwell_until` | string 或 null | 装卸停留的 UTC 毫秒截止时刻；仅在 LOADING/DUMPING 的停留计时中非 null |
| `history` | array | 按时间排列的 `{"status","at","event"}`，每次状态变化追加一项 |

任务列表、心跳 `task`、`GET /api/v1/fleet` 的 `trucks[].task` 和 WebSocket `task.update` 共用这里的完整任务对象，包含 `dwell_s` 与 `dwell_until`。显式 `mock_dwell_s` 的 Mock 联演任务按服务器收到 enter 的时刻开始计时；省略该字段的普通任务仍按客户端上报的 `at` 计时，保持原场景时间兼容性。重复 enter 不改变已经写入的 `dwell_until`。

`TO_LOAD`、`LOADING`、`HAULING`、`DUMPING` 合称运行态。

### 7.2 状态转移

| 当前状态 | 触发事件 | 下一状态 | 说明 |
| --- | --- | --- | --- |
| IDLE、COMPLETED | dispatch（HAUL） | TO_LOAD | 派发运石任务 |
| IDLE、COMPLETED | dispatch（INSPECT） | HAULING | 巡检直接进入巡航 |
| TO_LOAD | 进入 LOAD_ZONE | LOADING | 装料开始，下发 `ActuatorAction{mode:"LOAD"}` |
| LOADING | 装料完成：在 LOAD_ZONE 停留满该任务 `dwell_s`（默认 3 s，Mock 联演可显式 15 s） | HAULING | 满 `dwell_s` 的那一刻下发 `ActuatorAction{mode:"IDLE",alarm:false}` |
| LOADING | 未满 `dwell_s` 就离开 LOAD_ZONE | TO_LOAD | 需要重新进入装料位，下发 `ActuatorAction{mode:"IDLE",alarm:false}` 停止装料 |
| HAULING | 进入 DUMP_ZONE（运石任务） | DUMPING | 卸料开始，下发 `ActuatorAction{mode:"DUMP"}` |
| DUMPING | 卸料完成：在 DUMP_ZONE 停留满该任务 `dwell_s`（默认 3 s，Mock 联演可显式 15 s） | COMPLETED | 满 `dwell_s` 的那一刻下发 `ActuatorAction{mode:"IDLE",alarm:false}` |
| DUMPING | 未满 `dwell_s` 就离开 DUMP_ZONE | HAULING | 需要重新进入卸料位，下发 `ActuatorAction{mode:"IDLE",alarm:false}` 停止卸料 |
| HAULING | 巡检任务的 `duration_s` 到时 | COMPLETED | 只适用于巡检 |
| TO_LOAD、LOADING、HAULING、DUMPING | 收到 HIGH 或 CRITICAL 的 DetectionEvent | SAFETY_HOLD | 记录 `held_from`，下发锁死与告警 |
| TO_LOAD、LOADING、HAULING、DUMPING | 控制代理下发 `CarEnable{armed:false}`（急停） | SAFETY_HOLD | 同上 |
| SAFETY_HOLD | release（安全员确认） | `held_from`，没有则 IDLE | 需要变更时先确认围栏策略，再确认清除回执；失败保持 SAFETY_HOLD |
| IDLE、TO_LOAD、LOADING、HAULING、DUMPING、COMPLETED | reset | IDLE | 结束当前任务 |
| SAFETY_HOLD | reset | 拒绝，409 CONFLICT | 必须先 release |
| IDLE、COMPLETED、没有任务 | 收到 HIGH 或 CRITICAL 的 DetectionEvent | 不变 | 仍下发锁死与告警，另记录并广播告警 |
| SAFETY_HOLD | 收到 HIGH 或 CRITICAL 的 DetectionEvent | 不变，`held_from` 不变 | 再次下发锁死与告警 |

进入 `SAFETY_HOLD` 时依次下发两条命令，先把车锁死，再让车端进入告警：

```json
[{"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":false}},{"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true}}]
```

安全解除时下发：

```json
[{"service_id":"SmartCockpit","command_name":"ActuatorAction","paras":{"mode":"IDLE","alarm":false}}]
```

`held_from` 是 `LOADING` 或 `DUMPING`、而车已经不在对应装卸位时，解除后回到前一步（`TO_LOAD` 或 `HAULING`）；仍留在装卸位时回到装卸中，停留时间从解除时刻按该任务的 `dwell_s` 重新计满。联锁和复位立即取消当前截止点；解除或离位后旧期限不能补触发完成。

车在 `SAFETY_HOLD` 期间，围栏命中只更新 `zones`，不推进任务，也不下发任何车端命令，避免 `ActuatorAction` 的 `LOAD` 把车端联锁清掉。服务端保存的基础策略同样不动；安全解除时按最新 `zones` 恢复或重算并确认生效策略，再发送清除联锁命令。策略失败时不发送清除命令；若策略已确认但清除失败，已确认策略保持生效，任务仍联锁。例如 6.11 里处于 `SAFETY_HOLD` 的任务 `t-20261226-0008`，车在 12:03:40 驶入矿洞暗区：

```json
{"zone":"DARK_ZONE","event":"enter","at":"2026-12-26T12:03:40.000Z"}
```

```json
{"accepted":true,"truck_id":"DEMO-01","zones":["DARK_ZONE"],"task_status":"SAFETY_HOLD","commands":[]}
```

mock 模式下 `SIM-02` 由服务端自动循环作业：派发后在 `TO_LOAD` 停 2 s、`LOADING` 停 3 s、`HAULING` 停 5 s、`DUMPING` 停 3 s，进入 `COMPLETED` 后 5 s 自动复位并重新派车。`mock_dwell_s` 只影响显式传入该字段的 DEMO-01 任务，不改变 `SIM-02` 的自动周期和默认 3 s 任务的规则。Vue 也可以对 `SIM-02` 派车或复位。

## 8. 电子围栏与命中策略

围栏由 Vue 的电子围栏判定模块计算，进出通过 [6.6](#66-围栏事件上报-post-apiv1truckstruck_idgeofence-events) 上报，服务端执行下表的策略。矿区里有三处半透明围栏：矿洞暗区、装卸作业平台和坡道限速区。装卸平台分成装料位 `LOAD_ZONE` 和卸料位 `DUMP_ZONE` 两个逻辑区，和状态图的写法一一对应。

| 围栏 | 含义 | 进入时 | 离开时 |
| --- | --- | --- | --- |
| `DARK_ZONE` | 矿洞暗区 | 把 `auto_headlight` 改成 `true` 并下发 `EdgePolicy`，保证自动前照灯已开启。前照灯是否点亮仍由车端按 `LightPct` 判定，平台不直接驱动灯位 | 把 `auto_headlight` 恢复成进入前的值，下发 `EdgePolicy` |
| `LOAD_ZONE` | 装卸区的装料位 | 任务在 `TO_LOAD` 时进入 `LOADING`，下发 `ActuatorAction{mode:"LOAD",alarm:false}` | 任务在 `LOADING` 且未满该任务 `dwell_s` 时退回 `TO_LOAD`，下发 `ActuatorAction{mode:"IDLE",alarm:false}` 停止装料 |
| `DUMP_ZONE` | 装卸区的卸料位 | 运石任务在 `HAULING` 时进入 `DUMPING`，下发 `ActuatorAction{mode:"DUMP",alarm:false}` | 任务在 `DUMPING` 且未满该任务 `dwell_s` 时退回 `HAULING`，下发 `ActuatorAction{mode:"IDLE",alarm:false}` 停止卸料 |
| `RAMP_ZONE` | 坡道限速区 | 把 `speed_limit_pct` 改成 40（当前值更小时保持不变），另外两项不动 | 把 `speed_limit_pct` 恢复成进入前的值，下发 `EdgePolicy` |

| 枚举 | 取值 |
| --- | --- |
| 围栏 `zone` | `DARK_ZONE`、`LOAD_ZONE`、`DUMP_ZONE`、`RAMP_ZONE` |
| 动作 `event` | `enter`、`exit` |

下发时 `EdgePolicy` 的三个参数必须给全，所以服务端为每辆车保存当前策略，并记下每个围栏进入前被它改写的那一项。车辆的基础策略默认全开、限速 100，这时进出矿洞暗区不会改变策略，也就没有命令可发。调度员若事先关掉过自动前照灯，进入矿洞暗区时下发的是：

```json
{"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100}}
```

从基础策略驶入坡道限速区时下发：

```json
{"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":40}}
```

调度员关掉自动前照灯之后驶入矿洞暗区，再进入坡道限速区，最后驶出矿洞暗区（车还在坡道上），这时下发的是：

```json
{"service_id":"SmartCockpit","command_name":"EdgePolicy","paras":{"auto_headlight":false,"auto_fan":true,"speed_limit_pct":40}}
```

## 9. AI 检测事件 DetectionEvent

Android 的风险判定器满足防抖条件后上报，一条事件对应一次 `DetectionEvent`。

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `event_id` | string | 是 | UUID v4，作为幂等键 |
| `truck_id` | string | 是 | 上报时配置的车号 |
| `scenario` | enum | 是 | `ADAS`、`DMS`、`HELMET` |
| `event_type` | enum | 是 | `ADAS_COLLISION_RISK`、`DMS_DRIVER_ALERT`、`NO_HELMET` |
| `severity` | enum | 是 | `HIGH`、`CRITICAL` |
| `label` | string | 否 | 触发判定的模型原始类别名，如 `head`、`helmet`、`Closed Eye`、`Phone`、`Cigarette`、`person` |
| `confidence` | number | 否 | 置信度，0..1 |
| `distance_m` | number 或 null | 否 | ADAS 按框高估算的单目距离（米），其他场景为 `null` |
| `bbox` | array 或 null | 否 | 归一化目标框 `[x_min, y_min, x_max, y_max]`，各分量 0..1 |
| `frame_source` | enum | 否 | `camera` 实时取流，`sample` 测试图回放，`twin` 孪生画面 |
| `scene_mode` | enum | 否 | `reality` 现实画面，`twin` 孪生画面；与 `camera_facing` 一起标识 2×2 来源选择 |
| `camera_facing` | enum | 否 | `front` 前摄/驾驶舱，`rear` 后摄/前方道路 |
| `frame_id` | string 或 null | 否 | 对应镜头关联里的 `road_frame_id` |
| `occurred_at` | string | 是 | 连续命中的第一帧时刻 |
| `debounce` | object | 是 | 防抖字段，见下表 |

| 场景 `scenario` | 事件类型 `event_type` | 触发条件 | 严重级别 |
| --- | --- | --- | --- |
| `HELMET` | `NO_HELMET` | 单人安检出现完整裸头且未被安全帽覆盖，截断、多人或证据冲突时待复核 | 固定为 `CRITICAL` |
| `ADAS` | `ADAS_COLLISION_RISK` | 道路目标按距离或位置触发风险，双模型模式的车辆、坑洞、交通锥及 TTC 仅本地提示 | `HIGH` 或 `CRITICAL` |
| `DMS` | `DMS_DRIVER_ALERT` | 检出闭眼、玩手机、抽烟或未系安全带 | `HIGH` 或 `CRITICAL` |

场景与事件类型必须按上表配对，服务端对不配对的请求返回 400。

| 防抖字段 | 说明 |
| --- | --- |
| `debounce.confirm_frames` | 连续命中多少帧才生成事件 |
| `debounce.cooldown_ms` | 两条事件之间的最小间隔 |
| `debounce.suppressed_count` | 冷却期内被抑制的重复检出次数 |
| `occurred_at` | 这一段连续命中的第一帧时刻，而不是冷却结束的时刻 |

车机按同一类别累计连续帧。安全帽的已佩戴和无法判断均不产生解除指令。车辆接近时间仅作辅助提示，不能填入 `distance_m`。Android 氛围灯回读另核对 `AmbientOn`，仅当采样时间晚于命令发出时间和上一条有效采样，且值与命令匹配时显示新采样一致。回执判定仍按设备返回值执行。

三场景的样例。装卸区未戴安全帽，固定为 `CRITICAL`：

```json
{"event_id":"3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d","truck_id":"DEMO-01","scenario":"HELMET","event_type":"NO_HELMET","severity":"CRITICAL","label":"head","confidence":0.87,"distance_m":null,"bbox":[0.41,0.22,0.58,0.61],"frame_source":"camera","frame_id":"road-000173","occurred_at":"2026-12-26T12:03:10.123Z","debounce":{"confirm_frames":3,"cooldown_ms":3000,"suppressed_count":2}}
```

矿道前方近距目标，`HIGH`：

```json
{"event_id":"9d81c4a2-1f3e-4b7a-8c55-2e9f1d7a6b30","truck_id":"DEMO-01","scenario":"ADAS","event_type":"ADAS_COLLISION_RISK","severity":"HIGH","label":"person","confidence":0.74,"distance_m":4.2,"bbox":[0.30,0.35,0.52,0.90],"frame_source":"sample","frame_id":"road-000201","occurred_at":"2026-12-26T12:06:00.500Z","debounce":{"confirm_frames":5,"cooldown_ms":5000,"suppressed_count":0}}
```

任务已 `COMPLETED`、车还停在卸料位时，车机用测试图回放检出近距目标，`HIGH`：

```json
{"event_id":"e5b8d2c4-6a1f-4b7e-9c0d-2f4a6b8d0e13","truck_id":"DEMO-01","scenario":"ADAS","event_type":"ADAS_COLLISION_RISK","severity":"HIGH","label":"person","confidence":0.69,"distance_m":5.6,"bbox":[0.22,0.31,0.40,0.85],"frame_source":"sample","frame_id":null,"occurred_at":"2026-12-26T12:01:50.000Z","debounce":{"confirm_frames":5,"cooldown_ms":5000,"suppressed_count":0}}
```

驾驶员玩手机，`CRITICAL`：

```json
{"event_id":"c0a71b5e-2d9f-4c36-a8e4-6b1f3d9e2c77","truck_id":"DEMO-01","scenario":"DMS","event_type":"DMS_DRIVER_ALERT","severity":"CRITICAL","label":"Phone","confidence":0.91,"distance_m":null,"bbox":[0.52,0.40,0.68,0.66],"frame_source":"camera","frame_id":"cab-000305","occurred_at":"2026-12-26T12:07:10.000Z","debounce":{"confirm_frames":4,"cooldown_ms":8000,"suppressed_count":1}}
```

`HIGH` 和 `CRITICAL` 的处理相同。服务端收到事件后，按该车任务当前的状态处理：

| 该车任务的状态 | 任务变化 | 车端命令 |
| --- | --- | --- |
| 运行态（`TO_LOAD`、`LOADING`、`HAULING`、`DUMPING`） | 进入 `SAFETY_HOLD`，记录 `held_from` | 锁死并告警 |
| 已在 `SAFETY_HOLD` | 不变，`held_from` 也不变 | 再次下发锁死并告警 |
| `IDLE`、`COMPLETED` 或没有任务 | 不变 | 仍下发锁死并告警 |

锁死是先 `CarEnable{armed:false}`，再 `ActuatorAction{mode:"ALARM",alarm:true}`，顺序和报文见 [7.2](#72-状态转移)。告警同时通过 WebSocket 的 `alert` 推送，大屏高亮并在时间轴上标记。

任务不在运行态时被锁住的车不会自动解除：操作员确认风险消除后，通过 [6.14](#614-控制代理-post-apiv1control-proxy) 先下发 `ActuatorAction{mode:"IDLE",alarm:false}` 解除车端联锁，再按需下发 `CarEnable{armed:true}` 重新解锁。

### 9.1 告警时间轴 `GET /api/v1/trucks/{truck_id}/events`

返回该车最近的事件，新的在前。`limit` 默认 50、最大 200。每项是原 `DetectionEvent` 加上服务端的 `received_at`、处理结果和当时是否触发了联锁。

```json
{"truck_id":"DEMO-01","events":[{"event_id":"3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d","truck_id":"DEMO-01","scenario":"HELMET","event_type":"NO_HELMET","severity":"CRITICAL","label":"head","confidence":0.87,"distance_m":null,"bbox":[0.41,0.22,0.58,0.61],"frame_source":"camera","frame_id":"road-000173","occurred_at":"2026-12-26T12:03:10.123Z","debounce":{"confirm_frames":3,"cooldown_ms":3000,"suppressed_count":2},"received_at":"2026-12-26T12:03:10.400Z","task_status":"SAFETY_HOLD","hold_triggered":true,"commands":[{"command_name":"CarEnable","paras":{"armed":false},"status":"confirmed","result_code":0},{"command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true},"status":"confirmed","result_code":0}]}]}
```

## 10. WebSocket 广播

### 10.1 连接 `WS /api/v1/ws`

连接 `ws://主机:端口/api/v1/ws`，文本帧，内容是 UTF-8 的 JSON。服务端只推送，客户端不需要发送任何报文。每次广播的 `seq` 在服务端一次运行内严格递增；新连接的 `hello` 携带当前广播基线，不占用广播序号。客户端在同一连接忽略落后或重复的报文，发现跳号就重新调用 `GET /api/v1/fleet`；重连以新 `hello` 为准，不应用旧连接的重拉结果。服务端每 10 s 发一个 WebSocket 协议层的 ping，防止代理因空闲断开连接。

| `type` | 时机 | `data` |
| --- | --- | --- |
| `hello` | 连接建立后立即发送 | 与 `GET /api/v1/fleet` 相同的 `mode` 和 `trucks` |
| `fleet.update` | 周期广播，mock 2 Hz，live 不低于 1 Hz（读取缓存，不等待影子查询） | 只有 `trucks` |
| `task.update` | 任务状态变化时 | 变化后的 `task`（完整任务对象，见 [7.1](#71-任务对象)；包含 `dwell_s`、`dwell_until`） |
| `alert` | 收到检测事件时 | `truck_id`、事件 `event`、`received_at`、`task_status`、下发的 `commands` |
| `camera.link` | 收到镜头关联时 | 与 [6.7](#67-双路虚拟镜头关联占位-post-apiv1truckstruck_idcamera-links) 响应相同的字段 |

```json
{"type":"hello","seq":1,"server_time":"2026-12-26T12:00:01.000Z","data":{"mode":"mock","trucks":[{"truck_id":"DEMO-01","kind":"real","device_id":"1a2b3c4d5e_truck-02-board-01","online":true,"telemetry":{"Temp":23.4,"Humi":56,"LightPct":18,"AmbientOn":true,"MotorArmed":true,"SpeedPct":40,"FanPct":0,"ActuatorMode":"LOAD","SafetyHold":false,"LampMask":21,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false},"telemetry_source":{"kind":"sim","observed_at":"2026-12-26T12:00:01.000Z","reported_at":null,"age_ms":0},"policy":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100},"zones":["DARK_ZONE","LOAD_ZONE"],"tablet":{"online":true,"last_heartbeat_at":"2026-12-26T12:00:00.500Z","scenario":"HELMET","frame_source":"camera"},"task":{"task_id":"t-20261226-0007","truck_id":"DEMO-01","task_type":"HAUL","status":"LOADING","created_at":"2026-12-26T11:58:00.000Z","updated_at":"2026-12-26T12:00:00.000Z","held_from":null,"duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T11:58:00.000Z","event":"dispatch"},{"status":"LOADING","at":"2026-12-26T12:00:00.000Z","event":"enter LOAD_ZONE"}]},"last_alert":null}]}}
```

```json
{"type":"fleet.update","seq":42,"server_time":"2026-12-26T12:00:01.000Z","data":{"trucks":[{"truck_id":"SIM-02","kind":"sim","device_id":null,"online":true,"telemetry":{"Temp":32.0,"Humi":49,"LightPct":88,"AmbientOn":false,"MotorArmed":true,"SpeedPct":-40,"FanPct":13,"ActuatorMode":"IDLE","SafetyHold":false,"LampMask":8,"BuzzerEnabled":false,"BuzzerActive":false,"BuzzerAlarmActive":false},"telemetry_source":{"kind":"sim","observed_at":"2026-12-26T12:00:01.000Z","reported_at":"2026-12-26T12:00:01.000Z","age_ms":0},"policy":{"auto_headlight":true,"auto_fan":true,"speed_limit_pct":100},"zones":[],"tablet":{"online":false,"last_heartbeat_at":null,"scenario":null,"frame_source":null},"task":null,"last_alert":null}]}}
```

```json
{"type":"task.update","seq":43,"server_time":"2026-12-26T12:00:03.000Z","data":{"task":{"task_id":"t-20261226-0007","truck_id":"DEMO-01","task_type":"HAUL","status":"HAULING","created_at":"2026-12-26T11:58:00.000Z","updated_at":"2026-12-26T12:00:03.000Z","held_from":null,"duration_s":null,"history":[{"status":"TO_LOAD","at":"2026-12-26T11:58:00.000Z","event":"dispatch"},{"status":"LOADING","at":"2026-12-26T12:00:00.000Z","event":"enter LOAD_ZONE"},{"status":"HAULING","at":"2026-12-26T12:00:03.000Z","event":"loading done"}]}}}
```

```json
{"type":"alert","seq":45,"server_time":"2026-12-26T12:03:10.400Z","data":{"truck_id":"DEMO-01","event":{"event_id":"3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d","truck_id":"DEMO-01","scenario":"HELMET","event_type":"NO_HELMET","severity":"CRITICAL","label":"head","confidence":0.87,"distance_m":null,"bbox":[0.41,0.22,0.58,0.61],"frame_source":"camera","frame_id":"road-000173","occurred_at":"2026-12-26T12:03:10.123Z","debounce":{"confirm_frames":3,"cooldown_ms":3000,"suppressed_count":2}},"received_at":"2026-12-26T12:03:10.400Z","task_status":"SAFETY_HOLD","commands":[{"command_name":"CarEnable","paras":{"armed":false},"status":"confirmed","result_code":0},{"command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true},"status":"confirmed","result_code":0}]}}
```

```json
{"type":"camera.link","seq":44,"server_time":"2026-12-26T12:03:10.000Z","data":{"truck_id":"DEMO-01","cab_frame_id":"cab-000173","road_frame_id":"road-000173","captured_at":"2026-12-26T12:03:10.000Z"}}
```

## 11. 错误码表

所有错误响应的 body 都是同一个包络。`code` 是稳定的机器可读错误码，`message` 是给人看的中文说明，`details` 可省略，放与该错误相关的字段。

```json
{"error":{"code":"VALIDATION_ERROR","message":"请求参数不合法","details":{"field":"task_type","reason":"必须是 HAUL 或 INSPECT"}}}
```

| 错误码 | HTTP | 触发条件 |
| --- | --- | --- |
| `VALIDATION_ERROR` | 400 | 请求体不是合法 JSON，或字段缺失、类型错误、取值非法 |
| `UNAUTHORIZED` | 401 | live 模式下 IoTDA 返回 401，或本机没有配置 IoTDA 凭据 |
| `FORBIDDEN` | 403 | live 模式下 IoTDA 返回 403，IAM 身份没有查询影子或下发命令的权限 |
| `NOT_FOUND` | 404 | 路径里的任务不存在，或 live 模式下 IoTDA 返回 404（设备 ID 不存在） |
| `CONFLICT` | 409 | 状态机不允许的操作：车辆已有未结束的任务时派车；任务不在 `SAFETY_HOLD` 时解除；复位历史任务或 `SAFETY_HOLD` 任务 |
| `VEHICLE_REJECTED` | 409 | 设备回执的 `result_code` 不是 0，`details` 带 `result_code` |
| `VEHICLE_OFFLINE` | 503 | 设备离线或没有订阅命令主题（`IOTDA.014016`、`IOTDA.014112`） |
| `IOTDA_TIMEOUT` | 504 | 设备 20 秒内没有回执（`IOTDA.014111`），或 SDK 请求 IoTDA 超时 |
| `IOTDA_ERROR` | 502 | 其他 IoTDA 或网络错误，`details` 带上游的状态码和错误码 |
| `INTERNAL_ERROR` | 500 | 服务端未捕获的异常 |

调用方按 `error.code` 分支，不要按 `message` 的文字判断。401、403、`VEHICLE_OFFLINE` 和 `IOTDA_TIMEOUT` 四种是联调中最常见的，各有下面的样例。

```json
{"error":{"code":"UNAUTHORIZED","message":"IoTDA 凭据无效或已过期，请重新导入","details":{"http_status":401,"operation":"CreateCommand"}}}
```

```json
{"error":{"code":"FORBIDDEN","message":"IoTDA 拒绝访问：IAM 身份缺少命令下发权限","details":{"http_status":403,"operation":"CreateCommand"}}}
```

```json
{"error":{"code":"NOT_FOUND","message":"任务不存在","details":{"task_id":"t-20261226-9999"}}}
```

```json
{"error":{"code":"CONFLICT","message":"车辆已有未结束的任务","details":{"truck_id":"DEMO-01","task_id":"t-20261226-0008","status":"SAFETY_HOLD"}}}
```

```json
{"error":{"code":"VEHICLE_REJECTED","message":"设备拒绝执行命令","details":{"command_name":"VehicleMotion","result_code":2,"response":null}}}
```

```json
{"error":{"code":"VEHICLE_OFFLINE","message":"设备离线，命令未送达","details":{"truck_id":"DEMO-01","device_id":"1a2b3c4d5e_truck-02-board-01","iotda_error_code":"IOTDA.014016"}}}
```

```json
{"error":{"code":"IOTDA_TIMEOUT","message":"设备在 20 秒内没有回执","details":{"command_name":"VehicleMotion","iotda_error_code":"IOTDA.014111"}}}
```

```json
{"error":{"code":"IOTDA_ERROR","message":"IoTDA 请求失败","details":{"operation":"ShowDeviceShadow","cause":"ConnectionError"}}}
```

```json
{"error":{"code":"INTERNAL_ERROR","message":"服务端内部错误","details":{"request_id":"req-7f3a"}}}
```

## 12. 车号与设备映射

| 车号 | `kind` | 遥测来源 | 控制方式 |
| --- | --- | --- | --- |
| `DEMO-01` | `real` | live：IoTDA 设备影子；mock：模拟量 | live：`CreateCommand` 代理到实车；mock：模拟车辆 |
| `SIM-02` | `sim` | 服务端仿真 | 只作用于模拟车辆 |

- v0.2 只有这两辆车。车号格式是"大写字母加两位数字"，Android 持久化的 `TRUCK_ID` 填 `DEMO-01`。
- `DEMO-01` 对应的完整 IoTDA 设备 ID 由本机配置提供，不进仓库。Android 沿用 `IOTDA_DEVICE_ID`，孪生服务建议用同名配置项。
- Vue 现有矿区场景里的车辆就叫 `DEMO-01`，v0.2 沿用它作为实车映射。`SIM-02` 由孪生服务在两种模式下都提供。

## 13. 按任务取用

接任务前先读对应的一行，只看自己要用的章节。改了本文件就在同一个 PR 里同步受影响的端，并重跑 `python tools/check_contract.py`。

| 任务 | 做什么 | 要读的章节 | 实现时对齐这些 |
| --- | --- | --- | --- |
| #3 | STM32 核心状态机与协议编解码 | [2.3](#23-命令公共规则)–[2.8](#28-edgepolicy)、[3](#3-can-扩展帧协议)、[4.1](#41-安全锁运动看门狗与-safetyhold)–[4.4](#44-油门与转向的符号)、[13.1](#131-待总控确认的取舍) | 命令的四条校验规则、`result_code` 的取值、CAN 字节编码与非法帧处理、安全锁与看门狗、边缘自治默认参数 |
| #4 | FastAPI 孪生服务 | [6](#6-孪生服务-rest-api)–[11](#11-错误码表)、[13.1](#131-待总控确认的取舍) | 端点与样例、状态转移表、围栏策略、`DetectionEvent` 校验、WS 报文、错误包络与错误码 |
| #5 | Android 车机骨架与配置 | [2.2](#22-上报属性)–[2.10](#210-应用侧调用与-iotda-错误)、[6.4](#64-车机心跳-post-apiv1truckstruck_idheartbeat)、[6.5](#65-ai-检测事件上报-post-apiv1truckstruck_idevents)、[12](#12-车号与设备映射) | 影子读取、五条命令的下发与"车辆已确认"判定、心跳响应里的任务、`TWIN_SERVER_URL` 与 `TRUCK_ID` |
| #6 | STM32 外设接入与属性上报 | [2.2](#22-上报属性)、[4](#4-车端语义)、[5](#5-硬件接线与引脚映射) | 上报载荷与周期、灯具和风扇的规则、引脚分配表、定时器与复用约束 |
| #7 | Android ONNX 视觉流水线 | [9](#9-ai-检测事件-detectionevent)、[6.5](#65-ai-检测事件上报-post-apiv1truckstruck_idevents)、[13.1](#131-待总控确认的取舍) | 场景与事件类型的配对、严重级别、防抖字段的含义 |
| #8 | Vue 3D 大屏 | [6.6](#66-围栏事件上报-post-apiv1truckstruck_idgeofence-events)–[6.14](#614-控制代理-post-apiv1control-proxy)、[7](#7-调度任务与安全状态机)、[8](#8-电子围栏与命中策略)、[9.1](#91-告警时间轴-get-apiv1truckstruck_idevents)、[10](#10-websocket-广播)、[12](#12-车号与设备映射)、[13.1](#131-待总控确认的取舍) | 围栏进出上报、派车与复位与安全解除、控制代理、WS 报文、车号与围栏枚举 |
| #9 | STM32 CAN 三帧与 CAN 台架 | [3](#3-can-扩展帧协议) | 三条帧的编码、串口心跳行、台架本地 HTTP 接口 |
| #10 | 全栈回归验收 | 全部，加 `tools/check_contract.py` | 清理各端代码与契约之间的字段漂移，重跑校验并留存输出；`--only ac1` 到 `--only ac4` 可以按验收标准单独跑 |
| #11 | 三份课程报告 | 全部 | 物模型 JSON、帧定义表、接口清单、状态转移表、引脚分配表 |

### 13.1 待总控确认的取舍

下面几条是 Spec #1 和各 ticket 没有写死、或两处写法不一致的地方。本契约先按“本契约的写法”一列定稿，三端照此实现；总控改判时先改这里，再同步受影响的端。

| 议题 | 原文 | 本契约的写法 | 理由 |
| --- | --- | --- | --- |
| 哪些级别触发 `SAFETY_HOLD` | #1 的状态图写“CRITICAL AI 事件 / 急停”，用户故事 14 和 #4 写“HIGH/CRITICAL” | `HIGH` 和 `CRITICAL` 都触发 | 以更具体的用户故事和实现 ticket 为准；只认 `CRITICAL` 会让 ADAS、DMS 的 `HIGH` 事件只提示、不联锁 |
| 任务不在运行态时收到事件 | 原文没有写 | 任务不变，锁死与告警照发，不自动解除，由操作员经控制代理清除 | 安全联锁不应取决于有没有派车；统一处理最简单 |
| `VehicleMotion.duration_ms` 取 100..2000，运动看门狗却是 500 ms | 两处数字并存 | 参数校验仍按 100..2000，实际生效 `min(duration_ms, 500)` | Spec 同时规定了两个数；保住命令参数范围，车端以看门狗为准 |
| 前照灯和风扇没有单独的手动命令 | 五条命令里只有 `EdgePolicy` 涉及灯和风扇 | 两路外设只由车端边缘自治控制，平台只能用 `EdgePolicy` 开关自动化 | 与“STM32 边缘自治”的定位一致，避免平台和车端同时驱动同一个引脚 |
| `SafetyHold` 怎样置位和清除 | 属性只定义了布尔值 | `ActuatorAction.mode=ALARM` 置位并同时锁定，`IDLE`、`LOAD`、`DUMP` 清除 | 大屏要能从下发的命令推断联锁是否还在 |
| 孪生服务的鉴权 | 原文没有要求 | 普通接口的 401、403 来自 IoTDA 上游，实车驾控另有身份和权限校验 | 服务只在本机或可信局域网运行，与仓库“凭据由本机提供”的约定一致 |
| 围栏策略怎样恢复 | 原文只写“进入围栏自动下发限速/开灯策略” | 进入时记下被改写的那一项，离开时恢复成记下的值；限速只降不升 | 车辆可能同时处在两个围栏里，也可能被调度员改过策略 |

## 14. 变更记录

| 版本 | 日期 | 内容 |
| --- | --- | --- |
| v0.2.0 | 2026-12-26 | 首版（#2）。IoTDA 物模型 10 个属性与 5 条命令、CAN 三条扩展帧、车端语义、引脚分配表、孪生服务 REST 与 WebSocket、任务状态机、电子围栏、`DetectionEvent`、错误码表、车号约定。 |
| v0.2.1 | 2026-12-27 | #13 2×2 画面源选择：心跳与检测事件新增可选字段 `scene_mode`、`camera_facing`，`frame_source` 新增 `twin`；旧客户端不发送新增字段时保持兼容。 |
