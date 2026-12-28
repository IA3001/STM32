# 智慧矿卡整体方案详细设计说明书

车端控制、驾驶舱与指挥中心的接口和执行逻辑

## 摘要

本系统以一次运石任务串联车况采集、风险识别、派车和异常处置。STM32 负责本地控制，Android 车机负责图像推理与司机交互，孪生服务负责作业状态，三维大屏负责调度操作。车机通过设备影子读取状态，命令通过设备回执核对。主矿区使用服务端的任务记录，北采区在浏览器内独立演练。

本说明书面向系统设计、开发和验收人员。首次接入可依次核对部署模式、车号、物模型、命令回执与安全解除时序。设备属性、命令参数以及总线字节定义见第 7 至 9 章，附录 A 保留完整产品服务定义。

**关键词**　嵌入式控制　车载人机界面　设备影子　状态机　数字孪生

## 1　引言与需求概述

### 1.1　设计目标与适用范围

露天运输中，任务是否可以推进、控制器是否允许输出、车辆是否已经停止，分别取决于调度流程、设备状态和物理观测。《煤矿安全规程》对特定露天煤矿提出车辆安保要求[1]。本设计面向实验车辆与仿真车队，围绕上述三个问题组织接口，使司机、安全员、调度员和维护人员能够分别核查证据。

表 1　关键需求的实现位置与判定依据

| 需求 | 主要组件 | 检查依据 |
| --- | --- | --- |
| R01 车况监视 | 车端、云平台和驾驶舱 | 属性、来源、单位、上报与观测时刻一致 |
| R02 输出保护 | 控制核心和电机驱动 | 动力许可、联锁、命令有效期与 PWM 分别核查 |
| R03 风险识别 | 车机视觉引擎 | 观察场景、类别和连续帧，区分相机与回放 |
| R04 任务联锁 | 孪生任务状态机 | 核对中断前阶段、当前围栏、解除结果与动力状态 |
| R05 灯控回读 | 云端命令与影子 | 设备回执匹配后另取新样本，核查灯态 |
| R06 至 R08 | 主矿区、北采区及部署环境 | 区分服务状态和离线演练，另行规划生产审计 |

### 1.2　术语与时间约束

人机界面（HMI）向司机展示任务和车况。设备影子保存最近上报值，允许应用在设备暂时离线时读取历史状态。控制器局域网（CAN）用于台架通信。脉宽调制（PWM）调节实验电机和风扇的输出。孪生服务以车号管理车辆的数字状态。

设计采用三种时间尺度。车端运动期限最多 500 ms，属性上报间隔约 1 s，DHT11 采样间隔 2 s。一次运动可能发生在两次上报之间。判断短脉冲是否执行，应同步看控制器记录和输出波形。

## 2　总体架构与运行环境

### 2.1　连接方式与部署模式

![图 1　设备接入、任务通信与独立演练的边界](figures/architecture.png)

车机直连华为云 IoTDA 查询设备影子和下发命令，同时向孪生服务发送心跳与检测事件。大屏通过同源网关访问服务。Mock 模式下主车 DEMO-01 和辅车 SIM-02 均用模拟量。Live 模式下仅主车映射到云端设备，辅车继续仿真。车机的云端配置独立于服务模式，纯离线演示应留空设备凭据。

### 2.2　软硬件配置与建设顺序

表 2　运行环境与模块依赖

| 模块 | 运行基础 | 设计约束 |
| --- | --- | --- |
| 实验车 | STM32F103ZET6、ESP8266、TB6612 | C++17、STM32CubeF1 HAL，交叉编译与宿主逻辑测试分开 |
| 车机 | Android API 30 及以上 | JDK 17、SDK 36、Kotlin、Compose、CameraX、ONNX Runtime |
| 孪生服务 | Python 3.11 及以上 | FastAPI、设备接入 SDK，默认回环地址，使用内存状态 |
| 指挥大屏 | WebGL 2 浏览器 | Vue 3、TypeScript、Three.js、Vite，采用 Node.js 22.18+ 的 22 系列或 24.12+ |
| 台架 | Python、USB-CAN 和串口 | 虚拟适配器用于验证编码，实物验证需独立连接收发器 |

先在无设备环境核对控制规则和协议，再用模拟任务验证联锁与恢复。接入实验设备时从只读影子和灯控开始，涉及运动的试验另在隔离台架开展。

## 3　嵌入式采集与执行

### 3.1　资源分配

STM32F103ZE 提供定时器、模数转换、串口和 CAN 外设[2]。控制核心将传感器输入、时钟和命令转换成目标输出。引脚驱动层完成实际写入。MQTT 与 CAN 分别解码，校验通过后共享动力许可和联锁规则。

表 3　实验板外设分配与电气语义

| 模块 | 引脚与资源 | 采集或输出规则 |
| --- | --- | --- |
| 温湿度与亮度 | PG11，PF8 / ADC3_IN6 | DHT11 单总线校验失败时保留最近有效值。亮度越高，百分比越大 |
| 双轮驱动 | PB6、PB7，TIM4 通道 1、2 | 20 kHz PWM。PC0、PC1 与 PC3、PC4 分别控制两路方向，换向先撤 PWM |
| 风扇 | PA0，TIM2 通道 1 | PA6、PA7 控制方向。保留默认定时器映射，避免与串口冲突 |
| 五路功能灯 | PA5、PC5、PB1、PB2、PF11 | 低电平点亮，按位 0 至 4 表示前灯、锁定、装卸、风冷和云订阅 |
| 提示与扩展 | PB8，PA2、PA3 | 蜂鸣器高电平响，响 200 ms、停 300 ms。USART2 预留语音接口 |
| 无线与心跳 | PB10、PB11，PA9 | USART3 接无线模块，USART1 输出心跳。均为 115200 bit/s、8N1 |
| 总线 | PA11、PA12 | CAN1 接收、发送。P9 选择收发器侧，总线两端各接 120 Ω |

### 3.2　环境自治

自动前照灯在亮度不高于 30% 时打开，达到 40% 时关闭，区间内保持原值，避免临界点闪烁。自动风扇在温度不高于 30 ℃ 时停转，达到 45 ℃ 时满占空比，中间线性取整。关闭相应自动策略后保持当前输出。初始两项自动策略均开启，油门上限为 100%。

## 4　动力许可与任务联锁

### 4.1　控制器状态

上电时 MotorArmed 和 SafetyHold 均为假，动作处于 IDLE，输出为零。解锁后，油门先受策略上限约束，再与转向量相加、相减形成左右轮目标，最后分别裁剪。运动期限取请求时长与 500 ms 的较小值。到期只清零输出，撤销许可则同时锁定动力。

ALARM 模式置位 SafetyHold 并锁定动力。此时 MQTT 解锁与运动请求返回状态拒绝，CAN 动力帧整体丢弃。IDLE、LOAD、DUMP 可清除设备锁存，均不会自动授权动力。实际部署必须限制能够下发这些命令的主体，防止车机直连或台架操作绕过调度复核。

### 4.2　风险事件的执行顺序

![图 2　运行任务收到高危事件后的暂停、核查和恢复](figures/hold.png)

服务收到 HIGH 或 CRITICAL 事件后，先按事件标识去重，记录原作业阶段 held_from，再将运行任务置为 SAFETY_HOLD。随后依次请求 CarEnable 关闭动力和 ActuatorAction 进入 ALARM。返回结果分别记录。服务暂停只证明调度状态发生变化，设备执行和实际停稳需要独立确认。

安全解除时按最新区域重算策略。如需变更，先确认 EdgePolicy，再等待 IDLE 回执。任一步失败都保留任务联锁。解除成功后按现有位置恢复阶段，司机仍需按流程获得动力许可。

## 5　车载应用与边缘计算

### 5.1　界面和数据流

宽屏驾驶舱采用左侧导航，窄屏采用底部导航。设备配置在设置页导入，操作人员使用本地配置选择设备和服务地址。当前应用未提供独立的多角色登录体系。

表 4　车机页面与交互反馈

| 页面 | 输入与操作 | 输出与异常反馈 |
| --- | --- | --- |
| 驾驶视觉 | 选择安检、矿道或驾驶监测，切换回放和相机 | 显示目标框、置信度、提示语与事件上报结果。取流失败时保留来源说明 |
| 车况总览 | 查询影子并接收当前任务 | 分区展示五阶段进度、动力、灯态和环境值。仪表使用有符号油门百分比 |
| 车辆控制 | 选择动作并输入命令参数 | 区分请求失败、设备拒绝、执行确认和后续灯态回读 |
| 设置与连接 | 绑定车号、平台与服务地址 | 更换配置时停用旧队列内未发送的事件，迟到回执不覆盖新界面 |

### 5.2　视觉引擎

CameraX 为矿道与安检优先选择后摄，为驾驶监测优先选择前摄。每次运行一个场景。图像等比缩放到 320 × 320，灰边填 114，RGB 数值除以 255 并按通道排列。ONNX Runtime[3] 输出候选框，经逐类非极大值抑制后映射回原图。矿道双模型对同一帧分别识别道路使用者与障碍。

在双模型模式下，仅对上下边缘完整且高度至少为图宽 4% 的行人或动物估距。图宽为 W、框高为 h、参考高度为 H 时，估距为 0.8 × W × H ÷ h。行人取 1.65 m，动物取 0.60 m。两轮车按位置分级。车辆、交通锥、坑洞和前车接近时间仅作本地提示。

### 5.3　上报隔离

确认风险后立即更新画面并触发本地提示。网络发送使用先进先出队列，允许最多 16 条等待事件。配置缺失、排队已满和发送失败分别提示。切换场景会清除连续帧证据，避免不同模型的输出被拼成同一风险。

## 6　主矿区调度与电子围栏

### 6.1　任务状态机

主矿区以服务端任务为准。车机从心跳响应读取任务，大屏接收任务广播。任务变更时，服务检查同车当前任务，阻止重复派车。三维场景中的移动用于产生演练位置，不直接转换成车端运动指令。

表 5　主矿区状态转移与恢复规则

| 当前阶段 | 输入条件 | 结果 |
| --- | --- | --- |
| IDLE 或 COMPLETED | 派发 HAUL 或 INSPECT | 运石进入 TO_LOAD，巡检进入 HAULING |
| TO_LOAD | 进入 LOAD_ZONE | 转入 LOADING，开始装料计时 |
| LOADING | 停留满 3 s 或提前离开 | 满时进入 HAULING，提前离开退回 TO_LOAD |
| HAULING | 运石进入 DUMP_ZONE，或巡检计时结束 | 运石进入 DUMPING，巡检进入 COMPLETED |
| DUMPING | 停留满 3 s 或提前离开 | 满时进入 COMPLETED，提前离开退回 HAULING |
| 任一运行阶段 | 高危事件或经代理确认的锁死 | 保存中断位置，转入 SAFETY_HOLD。拒绝直接复位 |
| SAFETY_HOLD | 人工解除且必要回执成功 | 装卸仍在位时重计 3 s，已离位时回到前一阶段。无原状态时回到 IDLE |

### 6.2　多围栏叠加

进入坡道 RAMP_ZONE 时，上限取原值和 40% 的较小值。进入暗区 DARK_ZONE 时启用前照灯自动策略，实际点亮仍由车端光照决定。退出区域时恢复该策略原值，其他字段保持有效。联锁期间只更新区域集合，暂停动作和任务推进。

例如，车辆原上限为 30%，驶入坡道后仍为 30%。若在坡道中发生告警，随后离开坡道进入暗区，解除时应按新的位置重算自动灯和上限。直接重放中断前的整组参数会丢失新的区域约束。

## 7　设备接入与数据传播

### 7.1　产品和设备配置

华为云产品采用 MQTT 与 JSON，服务标识为 SmartCockpit。板端使用设备身份建立连接，应用侧使用独立授权的 SDK 配置。设备按 MQTT 订阅与发布机制[4]交换消息。订阅成功后立即上报，此后每 1,000 ms 上报一次。当前固件不附实时时钟时间，平台采用接收时刻。

表 6　SmartCockpit 十项只读属性

| 属性 | 类型／范围 | 数据含义 |
| --- | --- | --- |
| `Temp` / `Humi` | decimal，−20..80 °C（一步 0.1），int，0..100 %RH | 最近有效 DHT11 读数，首次未采到时省略两键。 |
| `LightPct` / `FanPct` | int，0..100 % | ADC 亮度，PWM 占空比，非转速。 |
| `AmbientOn` / `MotorArmed` | boolean | 氛围流水灯开关，动力是否许可。 |
| `SpeedPct` | int，−100..100 % | 裁剪后的有符号油门输出，不是 km/h 或轮速。 |
| `ActuatorMode` | enum | `IDLE / LOAD / DUMP / ALARM`。 |
| `SafetyHold` | boolean | 板端安全锁存。 |
| `LampMask` | int，0..31 | 五路功能灯位掩码，不含氛围灯。 |

### 7.2　一次上报与影子读取

设备向 `$oc/devices/{device_id}/sys/properties/report` 发布属性，服务质量等级为 QoS 0。以下载荷表示动力已锁定，功能灯中只有锁定灯亮。温湿度在首次有效采样前省略。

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

应用调用 ShowDeviceShadow[5]，按 service_id 从 shadow 数组选择服务，分别读取 reported.properties 和 reported.event_time。平台时间采用 UTC 紧凑格式。控制器省略采样时间时，不能据此测量传感器端到端延迟。

## 8　远程命令与状态回读

### 8.1　同步命令

应用在 `/v5/iot/{project_id}/devices/{device_id}` 下访问两个资源。GET /shadow 查询最近报告，POST /commands 调用 CreateCommand[6]。平台同步等待设备响应的超时时间为 20 s。运动输出期限始终由控制器独立判断。

表 7　命令参数与执行语义

| 命令 | 参数（均必填，无附加项） | 生效说明 |
| --- | --- | --- |
| `AmbientStrip` | `on`: boolean | 启停流水。 |
| `CarEnable` | `armed`: boolean | 许可或锁死动力。 |
| `VehicleMotion` | `throttle`, `steer`: int −100..100，`duration_ms`: int 100..2000 | 由看门狗裁定实际期限，回执回显请求，实际油门看 `SpeedPct`。 |
| `ActuatorAction` | `mode`: IDLE/LOAD/DUMP/ALARM，`alarm`: boolean | 模式控制装卸与锁存，鸣响标志可独立设置。 |
| `EdgePolicy` | `auto_headlight`, `auto_fan`: boolean，`speed_limit_pct`: int 20..100 | 三字段整体替换。 |

设备以 QoS 1 订阅 `$oc/devices/{device_id}/sys/commands/#`。请求末段为 `request_id={request_id}`。设备以 QoS 0 向同一设备前缀下的 `sys/commands/response/request_id={request_id}` 回应。保留消息和非法请求标识不触发执行。

### 8.2　灯控回读的判定过程

发送前记录最近有效样本时间和本次发送时间。HTTP 200 后继续检查响应体。只有 result_code 为整数 0，且 paras 的键、类型和值与请求严格一致，才显示设备确认。结果 1 表示参数无效，2 表示状态拒绝。MQTT 传输确认不能替代业务回执。

例如，12 时 00 分 01 秒发送开灯请求，设备回复成功。若读到上一次开灯留下的旧值，即使 AmbientOn 为真也不更新确认。只有灯态符合请求且样本时间同时晚于发送和基线，才显示新采样一致。现场应先校时，并用实物观察区分逻辑灯态与灯具故障。

## 9　CAN 台架与执行核验

### 9.1　数据帧格式

总线速率为 500 kbit/s。接收端只接受约定的 29 位扩展数据帧，先检查标识符、长度和全部字段，再应用动作。字节从 0 开始编号，有符号字段采用八位补码。下表列出实验协议编码示例。

表 8　扩展数据帧与合法载荷

| 帧 ID／DLC | 载荷 | 合法格式示例 |
| --- | --- | --- |
| `0x1ABCDE01`／1 | `on`（0/1） | `1ABCDE01#01`：开氛围灯。 |
| `0x1ABCDE02`／4 | `armed_flag`（0/1），`throttle_int8`、`steer_int8`（补码 −100..100），`ttl_100ms`（1..20） | `1ABCDE02#013C0005`：解锁，前进油门 60%，直行，请求 500 ms。锁死帧后三字节仍须合法但忽略。 |
| `0x1ABCDE03`／3 | `actuator_mode_enum`（0=IDLE，1=LOAD，2=DUMP，3=ALARM），`alarm_flag`（0/1），`speed_limit_pct`（20..100） | `1ABCDE03#030128`：告警、鸣响、限油门 40%。保持两项自动策略。 |

### 9.2　回执与异常分类

台架网页读取 GET /api/can/status，向 /api/can/ 下的 ambient、motion、actuator 三个资源发 POST 请求。虚拟适配器用于验证请求到字节的映射，不产生真实总线信号，也不模拟电机看门狗。

表 9　从发送请求到确认执行的观测点

| 层次 | 可检查的信息 | 仍需排查的问题 |
| --- | --- | --- |
| 应用与适配器 | 请求校验通过，适配器受理 | 总线是否真正传输 |
| CAN 通信 | 在隔离台架核对帧类型、长度和总线应答 | 目标控制器是否接受该指令 |
| 固件串口 | can_mode、can_errors、can_rx 和对应计数可回读，last_frame 与发送内容一致 | 电机驱动、灯具或线路是否正常 |
| 执行机构 | 核对输出波形、灯态和机械响应 | 记录实际延迟、复位和异常恢复情况 |

默认使用正常 CAN 节点配置并参与总线 ACK；静默接收仅用于显式诊断构建。没有匹配回执时标记执行未知，不自动重发运动指令。台架观察须同步保留故障前后的模式、错误和业务计数，避免将上一帧误认为本次确认。

## 10　孪生服务接口

### 10.1　请求与广播

以下路径共用 /api/v1 前缀。车号定位车辆，任务标识定位作业，事件标识用于幂等处理。客户端重新连接后应先核对快照，再接收状态变化。

表 10　指挥中心和车机使用的服务接口

| 方法与路径 | 生产者／用途 |
| --- | --- |
| `GET /health`，`GET /fleet` | Android/Vue 查健康、模式和车队快照。 |
| `POST /trucks/{truck_id}/heartbeat` | Android 带 `ts/scenario/frame_source` 等，接收当前任务。无实时帧时不能报 `camera`。 |
| `POST /trucks/{truck_id}/events`，`GET` 同路径 | Android 上报，Vue 查告警。校验 UUID v4、场景和类型配对、严重级别、UTC、防抖，支持归一化 `bbox`、置信度、米制 `distance_m` 和帧来源。 |
| `POST /trucks/{truck_id}/geofence-events` | Vue 上报 `zone/event/at`，可带场景坐标，返回有效区域、任务及命令结果。 |
| `POST /trucks/{truck_id}/camera-links` | 双路帧 ID 与 `captured_at` 的元数据接口，无像素或视频流。 |
| `GET /trucks/{truck_id}/telemetry` | 遥测历史，带来源和时间信息。 |
| `POST /tasks`，`GET /tasks`，`GET /tasks/{task_id}` | 派车、列表、单条，巡检 `duration_s` 10..3600，默认 60。 |
| `POST /tasks/{task_id}/reset`，`POST /tasks/{task_id}/release` | 只可复位当前且未联锁的任务，安全解除必须确认设备回执，不等同解锁。 |
| `POST /control-proxy` | Vue 代理 `SmartCockpit` 命令，区分已应用、拒绝、离线、超时。 |
| `WS /ws` | `hello` 初始，`fleet.update` mock 2 Hz、live 目标不低于 1 Hz，变化时 `task.update`、`alert`、`camera.link`。外层为 `type/seq/server_time/data`，`server_time` 是服务端消息时间，不是心跳请求中的 `ts`，广播频率非影子更新率。 |

### 10.2　检测事件与失败分支

检测事件使用 UUID v4，occurred_at 取首个命中帧的 UTC 时间。安检对应 NO_HELMET，矿道对应 ADAS_COLLISION_RISK，驾驶监测对应 DMS_DRIVER_ALERT。可附归一化框、置信度、距离和帧来源。空闲车收到高危事件仍发告警及锁定请求。

服务按 error.code 区分失败原因。参数错误为 400，任务冲突或车辆拒绝为 409，设备离线为 503，等待超时为 504。上游 401 或 403 应复核身份和授权。出现超时时先查状态，避免重复执行。

## 11　存储设计与恢复

### 11.1　数据归属

设备影子、服务进程和客户端偏好分别承担最新值、运行态与连接配置。当前版本未部署独立关系数据库。数据定位首先按车号，再按任务、事件或时间范围查询。

表 11　逻辑实体、关键字段与生命周期

| 实体 | 键与主要内容 | 写入来源及留存 |
| --- | --- | --- |
| 车辆与遥测 | truck_id、设备映射、属性、策略、在区集合 | 服务汇集影子或模拟数据，内存保留历史样本 |
| 车机心跳 | truck_id、ts、场景与帧来源 | 车机刷新连接状态，服务保存最近心跳 |
| 调度任务 | task_id、truck_id、status、held_from | 服务追加状态历史，用当前任务约束重复派车 |
| 视觉告警 | 事件标识、车号、时间、类别和结果 | 进程内去重。重启后不能依赖原去重记录 |
| 摄像机关联 | 两路帧标识、captured_at | 存储关联元数据，不传输实时视频像素 |
| 本地配置 | 车号、地址、设备身份配置 | 由部署环境提供。北采区演练状态仅存在当前页面 |

### 11.2　重启和生产扩展

服务重启会丢失内存中的任务与告警历史。恢复前需要重新核对设备影子、现场位置、动力许可和未结束的作业。若控制器仍有锁存，不能因服务显示空闲就判定车辆可用。

生产扩展应以车号和任务标识建立关联，事件标识设唯一约束。任务转移与待发命令应在同一事务中记录，设备确认另行追加。这样才能复核服务器在发出命令后、写入回执前重启的情况。还需定义保留期限、访问权限与异常恢复演练。

当前服务面向可信实验网络，未实现独立用户鉴权。转入生产网络前需要接入身份系统，限制操作范围并保留审计记录。

## 12　指挥中心与软件验收

### 12.1　两种场景的交互

主矿区将车辆标牌绑定到车队快照。调度员可查看遥测、任务历史与告警，发起派车、复位和安全解除。三维位置取自场景，车队属性根据服务模式标明来源。镜头关联只交换帧标识与时间。

北采区加载 Blender 制作的矿区和车辆 GLB 模型，以独立路网组织车道、工位和岔路。演练按到达时间选车，同一工位只允许一车占用。装料后必须先确认通道清空，再由司机确认发车。

![图 3　北采区独立演练中的装料位与发车确认](../team-demo/north.png)

### 12.2　验收顺序

主矿区先派发巡检，注入高危事件，核对任务暂停、两条命令结果和告警时间轴。解除后核对任务恢复、动力保持锁定和油门为零。另用过期影子、失败回执和装卸提前离位验证异常分支。

北采区连续派发两项任务，观察首车优先、后车等待、双路封闭和支路重开。卸料后检查车斗复位及返场。两套场景独立记录结果。实板部分需另测输出期限、总线回执、相机与声光提示。

## 13　设计结论与交付条件

本方案把车端输出、视觉事件和作业状态分别保留在各自的执行端。联调时先核对车号与运行模式，再按事件标识、任务历史、设备回执与新采样顺序重建一次操作。缺少某一环节的记录时，应在相应环节标记未知，避免由大屏状态推断物理结果。

现场部署还需要真实定位、独立身份授权和持久化审计。测试记录应注明机位、车辆、网络、载荷、时间基准和观察手段，便于重现差异。附录提供设备服务参数，供接入时逐项核对。

## 参考文献

[1] 应急管理部. [煤矿安全规程](https://www.mem.gov.cn/gk/tzgg/yjglbgg/202510/P020251016556340837604.pdf#page=144)[Z]. 应急管理部令第17号, 2025-07-24. 第五百五十四条.

[2] STMICROELECTRONICS. [STM32F103xC, STM32F103xD, STM32F103xE](https://www.st.com/resource/en/datasheet/stm32f103ze.pdf)[R/OL]. DS5792 Rev 13, 2018[2026-12-27].

[3] ONNX RUNTIME. [Deploy on Mobile](https://onnxruntime.ai/docs/tutorials/mobile/)[EB/OL]. [2026-12-27].

[4] OASIS. [MQTT Version 3.1.1](https://docs.oasis-open.org/mqtt/mqtt/v3.1.1/os/mqtt-v3.1.1-os.html)[S/OL]. (2014-10-29)[2026-12-27].

[5] 华为云. [设备接入 IoTDA API 参考](https://support.huaweicloud.com/api-iothub/api-iothub-pdf.pdf)[EB/OL]. 版本01, 2025-10-29[2026-12-27]. 查询设备影子数据.

[6] 华为云. [设备接入 IoTDA 应用侧 API 参考·下发设备命令 CreateCommand](https://support.huaweicloud.com/api-iothub/iot_06_v5_0038.html)[EB/OL]. [2026-12-27].

## 附录 A　SmartCockpit 产品物模型

以下 JSON 给出产品服务定义，包含十项只读属性、五条下行命令及各自的响应参数。配置既有产品时需保留其他服务。运行时的属性上报见第 7 章。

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
