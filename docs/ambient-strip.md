# 氛围灯控制接口

各组在自己的华为云 IoTDA 产品下配置 `SmartCockpit` 服务和 `AmbientStrip` 命令。入参 `on` 为必填布尔值。成功回执用同一字段回报执行后的状态。`true` 启用现有流水灯，`false` 关闭全部氛围灯。重复设置同一状态时保持灯效进度。

| 物模型项 | 值 |
| --- | --- |
| 服务 ID | `SmartCockpit` |
| 命令名称 | `AmbientStrip` |
| 下发参数 | `on`，`boolean`，必填 |
| 控制台生成的响应名称 | `cmdResponses` |
| 响应参数 | `on`，`boolean`，执行成功时必填 |

`main` 的实验固件使用 `AmbientStrip` 控制氛围灯。`course-archive` 中的课程版使用 `Light` 控制车灯。课程固件曾用子串匹配 `Light`，实验版使用不同的命令名和参数名。

## 下发与回执

Android 调用华为云 SDK 的 `CreateCommand`。目标项目、实例和设备使用本组部署配置。后续大屏接实车控制时，由服务端调用同一接口。

```http
POST /v5/iot/{project_id}/devices/{device_id}/commands
Content-Type: application/json
```

```json
{"service_id":"SmartCockpit","command_name":"AmbientStrip","paras":{"on":true}}
```

设备从 MQTT 主题 `$oc/devices/{device_id}/sys/commands/request_id={request_id}` 收到请求，通过字段名读取 JSON。设备执行前验证服务、命令和参数类型。执行后，用原 `request_id` 往 `$oc/devices/{device_id}/sys/commands/response/request_id={request_id}` 回执。成功时明确返回 `result_code=0` 及实际状态。失败时回非零 `result_code`，可省略 `paras`。

```json
{"result_code":0,"paras":{"on":true}}
```

IoTDA 将回执放在应用侧响应的 `response` 字段中。车机读到明确的 `result_code=0`，并且 `paras.on` 为与目标一致的布尔值时，显示车辆确认执行。回执只描述这次操作。实时灯状态可随设备属性上报。

## 业务扩展

- 复用 IoTDA 的 `service_id`、`command_name` 和 `paras`。设备 ID 和请求编号由 API 路径及 MQTT 主题提供。线上使用无缩进的 UTF-8 JSON。
- 目前 `AmbientStrip` 只定义 `on`。以后可增加亮度、颜色等可选参数，各自约定类型、范围和省略时的行为。发送方在目标设备支持后才发送新参数。设备对无法执行的控制参数回失败，避免只执行一部分便回成功。
- 保留 `on` 的类型和含义。需要改变旧命令行为时，定义新命令。车机可忽略回执中新增的字段。

## 部署与联调

1. 按[控制台指南配置物模型](iotda-console-guide.md#配产品并注册设备)。控制台生成的模型允许省略参数时，固件仍要求下发 `on`，车机确认成功也要求回执有 `on`。
2. 按[固件 IoTDA 配置](../1-STM32/README.md#配置-iotda)填写本组配置、重新构建并烧录。看到 `cloud: IoTDA online, subscribed` 后，在平板「控制」页依次关灯、开灯，同时检查实板和回执。

- **STM32。** MQTT 命令通过校验后调用 `AmbientLight::setEnabled()` 再回执。台架也可用 CAN 扩展帧 `1ABCDE01#01` 开灯、`1ABCDE01#00` 关灯。 [固件配置](../1-STM32/README.md#配置-iotda)
- **Android。** 导入本组配置，从「控制」操作。车机在收到匹配的设备回执后显示确认结果。 [车机联调](../2-HMI/android/README.md#氛围灯控制)
- **大屏。** 在服务端对接相同的 IoTDA 命令及回执校验。现有 CAN 台架页面可验证独立的虚拟和实板模式。 [CAN 台架](../1-STM32/can-simulator/README.md)

## 实板验收

- STM32F103ZET6 通过 ST-Link 烧录校验。COM7 记录了 CAN 自检成功、Wi-Fi 连接和 MQTT 订阅成功。
- 在 `SmartCockpit-MVP` 添加命令后，P25T 平板依次收到「车辆已确认关灯」和「车辆已确认开灯」。COM7 记录了 `cloud: ambient off` 和 `cloud: ambient on`。SWD 回读确认关灯时十个灯脚保持高电平，开灯时灯脚轮换拉低。
- 通过 IoTDA SDK 将 `on` 传成字符串 `"true"`，COM7 记录拒绝执行，应用侧收到 `result_code=1`。这次云端验收到平板回执、串口和 SWD 引脚，离线重试和云端命令后的灯光目视验收仍待各组实测。

华为云接口参考见根仓库 `docs/dev/设备接入 IoTDA API参考.pdf` 第 1.4.4.1.1 节及设备侧 MQTT/MQTTS 命令主题。
