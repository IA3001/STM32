::: {custom-style="CoverProject"}
智慧矿卡 · SmartMine Co-Pilot
:::

::: {custom-style="CoverTitle"}
智慧矿卡整体方案详细设计说明书
:::

| 学院/专业 | 指导教师 | 编写日期 |
| --- | --- | --- |
| 【待课程提交人填写】 | 【待课程提交人填写】 | 2026-12-27 |

| 班级 | 编写人学号 | 编写人姓名 |
| --- | --- | --- |
| 【待课程提交人填写】 | 【待课程提交人填写】 | 【待课程提交人填写】 |

::: {custom-style="FrontTitle"}
文件修订记录
:::

| 修订日期 | 版本 | 修订内容 | 修订人 | 审核人 |
| --- | --- | --- | --- | --- |
| 2026-12-27 | v0.2 报告稿 | 整理实现、数据、接口和联锁时序 | 【待课程提交人填写】 | 【待课程提交人填写】 |

::: {custom-style="FrontTitle"}
目录
:::

::: {custom-style="FrontTitle"}
摘要
:::

设计将动力输出、视觉判断和任务状态拆为三个边界：STM32 独立维持输出保护，Android 判定并上报视觉事件，FastAPI 孪生服务管理任务和代理命令，Vue 负责场景与调度交互。本文以代码与 `docs/smartmine-contract.md` 说明字段和时序，重点区分板端安全锁、孪生任务联锁和软件回执。默认 `mock` 是内存教学闭环；`live` 与真实执行的能力和风险另行验收。

# 第一章　引言

## 1.1 编写目的与读者对象

本文给课程评阅者和 STM32、车机、大屏的联调维护者使用，描述截至 2026-12-27 的 v0.2 设计和实现边界，用于从界面或台架追踪到协议和车端状态。不把模拟观测当作实物证明，也不把设计说明视为工业安全文件。

## 1.2 编制依据与术语

以 #1 为需求、#11 为报告验收、跨端契约为线协议依据，并以模块源码、README 及 #10 档案核对实现。课程附件 2 用于章节和封面组织，GB/T 8567—2006 仅参考其软件文档编制思路，不宣称已按国家标准审定。HAL 是硬件抽象层，PWM 是脉宽调制；MQTT 设备侧用于上报和回执，HTTPS SDK 调用在应用侧；WebSocket（WS）用于孪生广播；NMS 即非极大值抑制，IoU 即交并比。

# 第二章　需求概述

## 2.1 背景与设计目标

围绕矿道、坡道、暗区和装卸四类情境，把历史单灯控制和手动展示扩展为三个可独立排错的闭环：板上环境自治、车机检测与安全联锁、大屏任务与围栏协同。核心原则为默认动力禁止、指令及时间来源可核、分端可开发、链路失败时不隐含成功。已使用的设备和工业现场需求不能从课程示例直接推断。

## 2.2 需求分析、运行环境与进度

| 项目 | 当前设计约束 |
| --- | --- |
| 应用与功能 | 司机看本地告警，安全员确认解除，运维查回执，调度员看两车及任务。视觉单场景运行；大屏路径不直接驱动实车行驶。 |
| 数据与时效 | 区分车端属性时间、孪生观测时间和帧发生时间；车端运动期限最多 500 ms，不承诺远程制动时延。 |
| STM32 与台架 | STM32F103ZET6、STM32CubeF1 HAL、C++17、CMake/Arm GNU；Windows 的 Python 台架支持虚拟与 USB-CAN/串口；ESP8266 走 USART3。 |
| Android | Kotlin、Compose；JDK 17、SDK 36，最低 API 30；CameraX、ONNX Runtime、华为云 IoTDA SDK。 |
| 孪生与大屏 | Python 3.11+、`uv`、FastAPI；Vue 3、TypeScript、Three.js、Vite。默认孪生仅回环；前端通过 Vite 或同源网关代理。 |
| 阶段 | #10 记录 2026-12-27 的宿主、构建、Mock 及假 SDK 等验收；实板、相机、真实云待授权现场验收。第二阶段扩展不视为已交付。 |

# 第三章　建设方案

## 3.1 总体建设方案

::: {custom-style="FigureCaption"}
图 3-1　分层通信与控制路径（箭头表示主要数据方向）
:::

::: {custom-style="FlowDiagram"}
CAN 台架 → USB-CAN → STM32；USART1 心跳返回台架\
STM32 与 ESP8266 经 USART3 双向通信；ESP8266 经 MQTT 连接 IoTDA\
Android 与 IoTDA：HTTPS 影子、命令及结果\
Android → 孪生（REST）；Vue 与孪生：同源 REST、WS\
孪生与 IoTDA：HTTPS，仅 live 的实车映射
:::

车端 CAN 和 MQTT 进入同一逻辑，不为不同传输重复实现安全规则。Android 直连 IoTDA 不经 Vue；孪生控制代理只在 `live` 且映射到实车时使用云 SDK。台架层的 JSON 请求不是 CAN 线上帧；Vue 场景速度不是物模型 `SpeedPct`。

## 3.2 详细设计方案：固件采集与执行

`1-STM32/src/main.cpp` 组织初始化、CAN 轮询、外设采样、核心 `tick`、IoTDA 轮询和心跳。`1-STM32/core/truck_core.cpp` 负责命令校验、状态机、策略与目标输出，宿主可注入时钟、帧及传感值。`1-STM32/src/device_logic.cpp` 负责 DHT11 解码与校验、光敏换算、灯位和 TB6612 映射、PWM 时基及日志等外围计算。硬件端用 `MotorDrive` 维护 PWM、方向和看门狗；换向先撤去 PWM。Arduino 式延时等待不是运行模型；车端还有电机看门狗的 SysTick 保障，最终物理时延仍待示波验证。

| 外设／模块 | 资源与控制规则 |
| --- | --- |
| 双轮／`motor_drive.cpp` | TB6612；20 kHz TIM4 CH1/CH2（PB6/PB7）；PC0/PC1 和 PC3/PC4 为方向。先裁剪油门，左右轮分别用生效油门加/减转向，再各自按同一上限裁剪。零输出时撤 PWM 和方向。 |
| 风扇／`fan_pwm.cpp` | TIM2 CH1（PA0），PA6/PA7 方向；≤30 °C 为 0%，≥45 °C 为 100%，中间按温度线性取整。 |
| 温湿度、光敏 | PG11 单总线 DHT11，2000 ms 采样，校验失败保留最近有效值；PF8/ADC3_IN6 换算亮度百分比；≤30% 开头灯、≥40% 关，中间保持。 |
| 功能灯／`function_lamps.cpp` | GPIO 低亮：bit0 PA5 前灯、bit1 PC5 锁定、bit2 PB1 装卸、bit3 PB2 风冷、bit4 PF11 云订阅。氛围灯另计，`ALARM` 且 `alarm=true` 时五对常亮并暂停流水。 |
| 蜂鸣、语音接口 | PB8 高响，200 ms 响／300 ms 停；USART2（PA2/PA3，115200 8N1）只留非阻塞语音收发骨架，不包含 ASR02 词条。 |

上电 `MotorArmed=false`、输出零、`SafetyHold=false`、动作 `IDLE`。策略默认 `true/true/100`，关闭自动项保持该输出当前值。合法的一次运动生效为 `min(duration_ms, 500)` 毫秒；到期归零，`MotorArmed` 不变。`CarEnable(false)` 则直接撤销动力许可。`ALARM` 额外锁存 `SafetyHold` 并锁动力；`IDLE/LOAD/DUMP` 清锁存，但不会解锁动力。联锁中拒绝 MQTT 解锁/运动（结果 2），整批丢弃 CAN 动力帧。

## 3.3 系统详细设计：云平台、车机、大屏

**华为云产品和设备。** MQTT/JSON 产品的唯一实验服务是 `SmartCockpit`；各组使用自己的完整设备 ID 和路由，板端经 ESP8266 加入网络并订阅命令。调用主体持有各组授权的应用侧配置，与板端 MQTT 身份分开。订阅成功立即首报，此后每 1000 ms 上报，QoS 0；无 RTC 不附 `event_time`。端侧展示最近影子时不把观测时间冒充设备测量时间。

**应用层 APP。** `VehicleDashboard.kt` 设驾驶视觉、车况总览、车辆控制、设置与连接四页。`IotdaVehicleGateway` 经 SDK 查询影子和下发命令，`ShadowParser` 兼容数字型字符串，回执则严格按类型比对。`VehicleCloudViewModel` 管理状态、配置与任务横幅；`PrefsKeyValueStore` 使用 `SharedPreferences`，可清除或切回样例。未配置时走独立样例；不存在项目自建登录鉴权页，设置页用于导入或删除配置，不在文档填入密钥。

**边缘 AI。** `VisionController` 从 CameraX（RGBA、只保留最新帧）或资产样本切换帧源；DMS 优先前摄，ADAS 和 HELMET 优先后摄，缺首选时用另一镜头。无帧、退后台或无权限不得冒充实时。`YoloOnnxEngine` 统一作 320×320 letterbox、RGB/CHW 归一化、ONNX 推理、`[1,4+C,N]` 解码、逆变换及按类 NMS，再由 `VisionScenario` 计算风险。ADAS 对合适目标采用近似式 `d=0.8×图宽×目标参考高度/框高`，行人、车、动物参考 1.65/1.5/0.6 m；极小框不用于测距。按 5/10/20 m 和框位置分级，不做标定车距承诺。DMS 检测手机、闭眼、香烟或有眼部但无安全带框；HELMET 在裸头未有重叠合格的帽框时告警。三场景默认连续帧数／冷却分别是 ADAS 5/5000 ms、DMS 5/4000 ms、HELMET 3/3000 ms；HELMET 固定 `CRITICAL`。`VisionPipeline`、`VisionDebouncer`、`TwinClient` 负责事件、冷却、HTTP 与心跳；本地鸣响/震动和横幅不等同云端已收件。

**孪生和数字指挥大屏。** `twin_server/app.py` 校验 REST、启动周期任务、提供 WS；`service.py` 管理任务、围栏、告警、快照，`backend.py/live.py` 分别处理模拟和 SDK 适配。`DEMO-01` 的 live 影子来自 IoTDA，Mock 为模拟量；`SIM-02` 始终模拟。live 影子轮询独立于调度锁，WS 使用带时间的缓存；缺设备上报时间的成功查询按观测时间入历史，失败不复记缓存。`WorldPage.vue` 和 `world/` 按场景位置计算围栏，手动或巡航都只是场景运动；场景图元、告警和遥测分离，车模可由资产加载层替换。`dispatch/` 接快照、任务和广播，跳号时重拉车队；不接受重复、落后或旧连接的更新；未连服务时显示离线样例。告警标点取收到事件时的场景位置，不是事件 GPS。双路镜头目前仅关联字段预留，不推流。

# 第四章　程序执行流程

## 4.1 采集信息传播过程

车端 `采样 → 核心自治 → 输出／属性 → MQTT → IoTDA 影子 → SDK 消费`；采样失效不制造温湿度，旧值不标为新的传感测量。车机 `帧源 → 模型 → 风险 → 本地提示＋事件 → 孪生`；`occurred_at` 是连续命中第一帧，不是服务收到时间。大屏 `本机位置 → 围栏 enter/exit → 孪生策略 → 命令回执＋视图更新`；暗区只启用自动前照灯，坡道取当前限值与 40% 的较小值，离开恢复各项进入前基值。装卸平台分 `LOAD_ZONE` 和 `DUMP_ZONE` 两区。

## 4.2 命令信息传播与安全联锁

::: {custom-style="FigureCaption"}
图 4-1　运行任务收到风险事件后的时序
:::

::: {custom-style="FlowDiagram"}
① Android → 孪生：POST 检测事件（HIGH／CRITICAL）\
② 孪生：按事件 ID 去重，记录 held_from，置 SAFETY_HOLD\
③ 孪生 → Mock／IoTDA：CarEnable(armed=false)，再发 ALARM\
④ 孪生 → Vue：任务／告警、各命令结果；失败不视为已停\
⑤ 安全员 → 孪生：现场确认后提交安全解除请求\
⑥ 孪生重算并确认围栏策略，再发 IDLE；确认回执后恢复并广播任务
:::

| 当前任务状态 | 触发条件 | 下一状态与边界 |
| --- | --- | --- |
| `IDLE` 或 `COMPLETED` | 派发 `HAUL`／`INSPECT` | 分别进入 `TO_LOAD`／`HAULING`；已有运行或联锁任务时拒绝重复派发。 |
| `TO_LOAD` → `LOADING` | 驶入 `LOAD_ZONE` | 装料动作；停留满 3 s 后结束装料并进入 `HAULING`；提前退出则退回 `TO_LOAD`。 |
| `HAULING` → `DUMPING` | 运石进入 `DUMP_ZONE` | 卸料动作；停留满 3 s 后 `COMPLETED`；提前退出则回到 `HAULING`。巡检只按 `duration_s` 结束。 |
| 任一运行态 | 高危视觉事件，或控制代理确认锁死 | `SAFETY_HOLD`。围栏只更新 `zones`，不发动作或策略，不推进任务；禁止直接 `reset`。 |
| `SAFETY_HOLD` | 安全解除 `release` | 确认生效策略和清除回执后，任务回 `held_from`，缺失则 `IDLE`；原在装卸位但车已离位则退回前一阶段，仍在位则重计 3 s。 |
| 空闲、完成或无任务 | 高危视觉事件 | 任务不变，仍尝试锁死及告警；重复 UUID 返回服务已存结果。 |

任务 `SAFETY_HOLD` 和板端 `SafetyHold` 不是同一变量；云端代理失败时不把任务联锁转译为物理停车。安全解除先按最新围栏重算策略（退出坡道恢复基础限值，仍在坡道则保留约束），需变更时先确认 `EdgePolicy`，再等 `ActuatorAction{mode:"IDLE",alarm:false}` 确认后恢复并广播任务。未确认或失败时任务保持联锁，服务返回对应错误。动力不会自动解锁；影子和实物仍须按各自验收口径核对。真实停车、隔离及断电由现场人员负责。

# 第五章　接口设计

## 5.1 嵌入式设备和华为云接口

**表 5-1　`SmartCockpit` 十项只读属性**

| 属性 | 类型／范围 | 数据含义 |
| --- | --- | --- |
| `Temp` / `Humi` | decimal，−20..80 °C（一步 0.1）；int，0..100 %RH | 最近有效 DHT11 读数；首次未采到时省略两键。 |
| `LightPct` / `FanPct` | int，0..100 % | ADC 亮度；PWM 占空比，非转速。 |
| `AmbientOn` / `MotorArmed` | boolean | 氛围流水灯开关；动力是否许可。 |
| `SpeedPct` | int，−100..100 % | 裁剪后的有符号油门输出，不是 km/h 或轮速。 |
| `ActuatorMode` | enum | `IDLE / LOAD / DUMP / ALARM`。 |
| `SafetyHold` | boolean | 板端安全锁存。 |
| `LampMask` | int，0..31 | 五路功能灯位掩码，不含氛围灯。 |

属性上报 JSON 示例（契约 §2.2，非实物数据）。这是设备经 MQTT 上报的运行时数据，`services[].properties` 保存属性值，不用于配置 IoTDA 产品物模型；产品配置定义见 §5.1.1。

```json
{
  "services": [{
    "service_id": "SmartCockpit",
    "properties": {
      "Temp": 23.4, "Humi": 56, "LightPct": 62,
      "AmbientOn": true, "MotorArmed": false, "SpeedPct": 0,
      "FanPct": 0, "ActuatorMode": "IDLE", "SafetyHold": false,
      "LampMask": 2
    }
  }]
}
```

**表 5-2　五条 IoTDA 命令及参数**

| 命令 | 参数（均必填，无附加项） | 生效说明 |
| --- | --- | --- |
| `AmbientStrip` | `on`: boolean | 兼容 v0.1；启停流水。 |
| `CarEnable` | `armed`: boolean | 许可或锁死动力。 |
| `VehicleMotion` | `throttle`, `steer`: int −100..100；`duration_ms`: int 100..2000 | 由看门狗裁定实际期限；回执回显请求，实际油门看 `SpeedPct`。 |
| `ActuatorAction` | `mode`: IDLE/LOAD/DUMP/ALARM；`alarm`: boolean | 模式控制装卸与锁存；鸣响标志可独立设置。 |
| `EdgePolicy` | `auto_headlight`, `auto_fan`: boolean；`speed_limit_pct`: int 20..100 | 三字段整体替换。 |

设备订阅 `$oc/devices/{device_id}/sys/commands/#`（QoS 1）；请求主题末段 `request_id={request_id}`，回执用 `sys/commands/response/request_id={request_id}`（QoS 0，ID 不变）；属性走 `sys/properties/report`。下发体例如 `{"service_id":"SmartCockpit","command_name":"CarEnable","paras":{"armed":false}}`。回执 `{"result_code":0,"paras":{"armed":false}}` 才是此示例业务执行确认；1 校验失败、2 状态拒绝，不带 `paras`。保留消息或非法请求主题标识不回执；MQTT PUBACK 不是应用回执。

### 5.1.1 IoTDA 产品物模型定义 JSON

以下 JSON 将契约 §2.9 的完整 `SmartCockpit` 服务定义放入产品的 `service_capabilities` 数组，供核对控制台配置或组装 `UpdateProduct` 请求。它定义十项非必填只读属性、五条命令及各自的 `cmdResponses` 参数，并非 MQTT 属性上报，也不是可直接覆盖已有产品的完整请求；更新现有产品时须保留其他服务。

```json
{
  "service_capabilities": [
    {
      "service_id": "SmartCockpit", "service_type": "SmartCockpit",
      "description": "智慧矿卡车端服务：10 个上报属性与 5 条下行命令",
      "option": "Mandatory",
      "properties": [
        {
          "property_name": "Temp", "data_type": "decimal", "required": false,
          "min": "-20", "max": "80", "step": 0.1, "unit": "°C", "method": "R",
          "description": "DHT11 温度"
        },
        {
          "property_name": "Humi", "data_type": "int", "required": false,
          "min": "0", "max": "100", "step": 1, "unit": "%", "method": "R",
          "description": "DHT11 相对湿度"
        },
        {
          "property_name": "LightPct", "data_type": "int", "required": false,
          "min": "0", "max": "100", "step": 1, "unit": "%", "method": "R",
          "description": "光敏亮度百分比，100 最亮"
        },
        {
          "property_name": "AmbientOn", "data_type": "boolean", "required": false,
          "method": "R", "description": "氛围灯流水开关"
        },
        {
          "property_name": "MotorArmed", "data_type": "boolean", "required": false,
          "method": "R", "description": "动力解锁状态"
        },
        {
          "property_name": "SpeedPct", "data_type": "int", "required": false,
          "min": "-100", "max": "100", "step": 1, "unit": "%", "method": "R",
          "description": "当前生效的油门输出百分比"
        },
        {
          "property_name": "FanPct", "data_type": "int", "required": false,
          "min": "0", "max": "100", "step": 1, "unit": "%", "method": "R",
          "description": "风扇 PWM 占空比"
        },
        {
          "property_name": "ActuatorMode", "data_type": "enum", "required": false,
          "enum_list": ["IDLE", "LOAD", "DUMP", "ALARM"], "method": "R",
          "description": "装卸动作模式"
        },
        {
          "property_name": "SafetyHold", "data_type": "boolean", "required": false,
          "method": "R", "description": "安全联锁锁存"
        },
        {
          "property_name": "LampMask", "data_type": "int", "required": false,
          "min": "0", "max": "31", "step": 1, "method": "R",
          "description": "5 路功能灯位掩码"
        }
      ],
      "commands": [
        {
          "command_name": "AmbientStrip",
          "paras": [
            {
              "para_name": "on", "data_type": "boolean", "required": true,
              "description": "true 启用流水灯，false 关闭"
            }
          ],
          "responses": [
            {
              "response_name": "cmdResponses",
              "paras": [
                {"para_name": "on", "data_type": "boolean", "required": true}
              ]
            }
          ]
        },
        {
          "command_name": "CarEnable",
          "paras": [
            {
              "para_name": "armed", "data_type": "boolean", "required": true,
              "description": "true 解锁动力，false 锁死"
            }
          ],
          "responses": [
            {
              "response_name": "cmdResponses",
              "paras": [
                {"para_name": "armed", "data_type": "boolean", "required": true}
              ]
            }
          ]
        },
        {
          "command_name": "VehicleMotion",
          "paras": [
            {
              "para_name": "throttle", "data_type": "int", "required": true,
              "min": "-100", "max": "100", "step": 1, "unit": "%",
              "description": "油门百分比，正前进负倒车"
            },
            {
              "para_name": "steer", "data_type": "int", "required": true,
              "min": "-100", "max": "100", "step": 1,
              "description": "转向百分比，正右转负左转"
            },
            {
              "para_name": "duration_ms", "data_type": "int", "required": true,
              "min": "100", "max": "2000", "step": 1, "unit": "ms",
              "description": "期望持续毫秒数"
            }
          ],
          "responses": [
            {
              "response_name": "cmdResponses",
              "paras": [
                {"para_name": "throttle", "data_type": "int", "required": true},
                {"para_name": "steer", "data_type": "int", "required": true},
                {"para_name": "duration_ms", "data_type": "int", "required": true}
              ]
            }
          ]
        },
        {
          "command_name": "ActuatorAction",
          "paras": [
            {
              "para_name": "mode", "data_type": "enum", "required": true,
              "enum_list": ["IDLE", "LOAD", "DUMP", "ALARM"],
              "description": "装卸动作模式"
            },
            {
              "para_name": "alarm", "data_type": "boolean", "required": true,
              "description": "true 时蜂鸣器脉冲鸣响"
            }
          ],
          "responses": [
            {
              "response_name": "cmdResponses",
              "paras": [
                {
                  "para_name": "mode", "data_type": "enum", "required": true,
                  "enum_list": ["IDLE", "LOAD", "DUMP", "ALARM"]
                }, {"para_name": "alarm", "data_type": "boolean", "required": true}
              ]
            }
          ]
        },
        {
          "command_name": "EdgePolicy",
          "paras": [
            {
              "para_name": "auto_headlight", "data_type": "boolean",
              "required": true, "description": "光敏自动前照灯"
            },
            {
              "para_name": "auto_fan", "data_type": "boolean", "required": true,
              "description": "温度自动风扇"
            },
            {
              "para_name": "speed_limit_pct", "data_type": "int", "required": true,
              "min": "20", "max": "100", "step": 1, "unit": "%",
              "description": "油门绝对值上限百分比"
            }
          ],
          "responses": [
            {
              "response_name": "cmdResponses",
              "paras": [
                {
                  "para_name": "auto_headlight", "data_type": "boolean",
                  "required": true
                },
                {"para_name": "auto_fan", "data_type": "boolean", "required": true},
                {
                  "para_name": "speed_limit_pct", "data_type": "int",
                  "required": true
                }
              ]
            }
          ]
        }
      ]
    }
  ]
}
```

## 5.2 华为云和手机 APP 接口

`ShowDeviceShadow` 对应 `GET /v5/iot/{project_id}/devices/{device_id}/shadow`，取 `shadow[]` 中 `SmartCockpit` 的 `reported.properties/event_time`；`CreateCommand` 对应 `POST /v5/iot/{project_id}/devices/{device_id}/commands`。只有 HTTP 200 且回执严格为整数 0，`paras` 的键、值与 JSON 类型精确一致，才提示车辆已确认；200 也可能意味着超时或拒绝。`IOTDA.014111` 映射超时，`IOTDA.014016/014112` 映射离线或未订阅；401、403、404 分别核对凭据、权限、设备 ID。Mock 的 `applied` 只描述模拟状态。

## 5.3 外接接口：CAN 台架与孪生 API

**表 5-3　500 kbit/s、29 位扩展数据帧（字节顺序自 byte 0）**

| 帧 ID／DLC | 载荷 | 合法格式示例 |
| --- | --- | --- |
| `0x1ABCDE01`／1 | `on`（0/1） | `1ABCDE01#01`：开氛围灯。 |
| `0x1ABCDE02`／4 | `armed_flag`（0/1），`throttle_int8`、`steer_int8`（补码 −100..100），`ttl_100ms`（1..20） | `1ABCDE02#013C0005`：解锁，前进油门 60%，直行，请求 500 ms。锁死帧后三字节仍须合法但忽略。 |
| `0x1ABCDE03`／3 | `actuator_mode_enum`（0=IDLE，1=LOAD，2=DUMP，3=ALARM），`alarm_flag`（0/1），`speed_limit_pct`（20..100） | `1ABCDE03#030128`：告警、鸣响、限油门 40%。保持两项自动策略。 |

台架同源 API 为 `GET /api/can/status` 和 `POST /api/can/{ambient,motion,actuator}`（花括号表示三条独立路径）。虚拟台架无硬件发送、不模拟看门狗；实板以 USART1 115200 8N1 心跳核对 `can_rx` 与对应命令计数各加一、其余不变、`last_frame` 精确匹配（旧氛围灯兼容 `last_ambient`）。适配器受理、总线 ACK、固件执行回执、实物响应是四层证据。默认静默；ACK 构建只供隔离台架适用。没有匹配回执时标执行未知，不自动重试。

**表 5-4　孪生接口（路径均加 `/api/v1` 前缀）**

| 方法与路径 | 生产者／用途 |
| --- | --- |
| `GET /health`；`GET /fleet` | Android/Vue 查健康、模式和车队快照。 |
| `POST /trucks/{truck_id}/heartbeat` | Android 带 `ts/scenario/frame_source` 等，接收当前任务。无实时帧时不能报 `camera`。 |
| `POST /trucks/{truck_id}/events`；`GET` 同路径 | Android 上报，Vue 查告警。校验 UUID v4、场景和类型配对、严重级别、UTC、防抖；支持归一化 `bbox`、置信度、米制 `distance_m` 和帧来源。 |
| `POST /trucks/{truck_id}/geofence-events` | Vue 上报 `zone/event/at`，可带场景坐标；返回有效区域、任务及命令结果。 |
| `POST /trucks/{truck_id}/camera-links` | 双路帧 ID 与 `captured_at` 的元数据接口，无像素或视频流。 |
| `GET /trucks/{truck_id}/telemetry` | 遥测历史，带来源和时间信息。 |
| `POST /tasks`；`GET /tasks`；`GET /tasks/{task_id}` | 派车、列表、单条；巡检 `duration_s` 10..3600，默认 60。 |
| `POST /tasks/{task_id}/reset`；`POST /tasks/{task_id}/release` | 只可复位当前且未联锁的任务；安全解除必须确认设备回执，不等同解锁。 |
| `POST /control-proxy` | Vue 代理 `SmartCockpit` 命令；区分已应用、拒绝、离线、超时。 |
| `WS /ws` | `hello` 初始；`fleet.update` mock 2 Hz、live 目标不低于 1 Hz；变化时 `task.update`、`alert`、`camera.link`。外层为 `type/seq/server_time/data`（契约 §10.1），`server_time` 是服务端消息时间，不是心跳请求中的 `ts`；广播频率非影子更新率。 |

事件配对为 ADAS/`ADAS_COLLISION_RISK`、DMS/`DMS_DRIVER_ALERT`、HELMET/`NO_HELMET`。错误包络 `error.code/message/details`：非法请求 400 `VALIDATION_ERROR`，非法状态 409 `CONFLICT`，车辆拒绝 409 `VEHICLE_REJECTED`；上游异常含 401、403、404、503 `VEHICLE_OFFLINE`、504 `IOTDA_TIMEOUT`、502 `IOTDA_ERROR`，内部异常为 500。技术报告结合 #10 证据解释适用边界。

# 第六章　数据库详细设计

v0.2 无独立数据库也无持久审计承诺。服务进程内按车号管理车辆、围栏、策略、设备快照及心跳，按 task ID 管理任务与状态历史，按事件 ID 去重并保存告警结果；遥测历史同样留在服务内存，重启不保留调度历史。IoTDA 影子是外部设备最新状态，不是本地数据库；Android 偏好仅保存本地配置，不能替代服务端权限控制。后续如引入持久化，需定义保留期、幂等键作用域、访问控制及重启恢复测试后再上线。

# 第七章　软件实现与验收入口

先以各模块 README 的宿主测试、Android 样例、孪生 `--mode mock` 和同源 Vue 验证输入输出，再查 #10 实测归档。车机设置替代独立登录页；大屏可从三维驾驶页和遥测页分别观察围栏、两车来源、任务、告警和回执。进程重启、旧影子、代理失败、真实相机权限等场景要分别看待；技术研究报告给出可引用的数据，现阶段不据此判定工业可用性。

# 第八章　参考文献

1. IA3001/STM32 [#1 父需求](https://github.com/IA3001/STM32/issues/1)、[#11 报告验收](https://github.com/IA3001/STM32/issues/11)。
2. `docs/smartmine-contract.md` §§2–12、`docs/t9-regression.txt`、三端 README 与源码（集成基线 `d99b3c38fd4913e6b3e6175efb0e28143c3541c9`）。
3. `icongyou/T5智能网联汽车/2附件/ec1ba9dede6548818af4ec15a7cd674d.docx`（章节和封面布局来源）；《设备接入 IoTDA API 参考》和 STM32F103xC/D/E 数据手册见契约引用。
