# 智慧矿卡 · 实验分支

固件、Android 车机和 Vue 大屏在同一个仓库开发。各组可以用自己的战舰板、平板、网络和华为云 IoTDA 资源独立运行，协作时共享物模型、命令和验收方法。先用本地样例和仿真跑通自己的模块，再接本组的云端与硬件。

`v0.1` 是本实验工程的里程碑分支。从仓库运行 `git fetch origin`、`git switch v0.1` 即可进入。`master` 保留课程版联调工程。对照老师的资料时，实验版的 `AmbientStrip` 控制氛围灯，课程版的 `Light` 控制车灯。

## 从哪里开始

| 入口 | 负责什么 | 第一次运行 |
| --- | --- | --- |
| [1-STM32](1-STM32/README.md) | 战舰板、灯效、CAN 收帧和 IoTDA 设备侧接入 | 在目录里运行 `build.ps1` 或 `build.bat`。按固件说明烧录后先看 USART1 启动日志和心跳。 |
| [2-HMI](2-HMI/README.md) | Android 车机、车况、车辆控制和后续的平板相机识别 | 在 Android Studio 打开 `2-HMI/android/`，用 JDK 17 构建运行。先在「车况」切换两条样例。 |
| [3-Vue](3-Vue/README.md) | 开放矿区仿真，以及后续的实车数字孪生与调度界面 | 在目录里运行 `start.ps1` 或 `start.bat`。按终端地址打开首页，接管作业员并试驾。 |
| [CAN 台架](1-STM32/can-simulator/README.md) | 从 CLI 或浏览器复现氛围灯命令并查看回执 | 安装 `uv` 后，在根目录运行 `uv run --locked --project 1-STM32/can-simulator python -E 1-STM32/can-simulator/src/can_tool.py demo`。 |

## 课程资料与联调记录

- 课程任务和模板在 [`icongyou/`](icongyou/)，课堂转写在 [`records/`](records/)。
- CAN 手册、引脚表、板卡说明和供应商例程在 [`docs/`](docs/)，文档转换工具的源码在 [`tools/`](tools/)。
- 云端配置、MCP、CAN 和三端联调过程见[联调经验](notes/智慧矿卡_联调经验.md)。

## 通信架构

```mermaid
flowchart LR
    HMI["Android 车机"] <-->|"HTTPS · 查影子、下发命令"| IoTDA["华为云 IoTDA"]
    IoTDA <-->|"MQTT · 命令、设备回执"| ESP["ESP8266"]
    ESP <-->|"USART3 · AT 指令 / MQTT 字节"| STM["STM32"]
    STM -->|"GPIO"| LEDs["氛围灯"]
    STM -->|"USART1 · 调试日志"| Console["电脑串口终端"]
    Bench["CAN 台架网页"] <-->|"本机 HTTP / JSON"| Python["Python 台架服务"]
    Python -->|"ControlCAN.dll / USB"| Adapter["USB-CAN 转接器"]
    Adapter -->|"CANH / CANL · CAN 帧"| STM
    World["Vue 矿区页"] -->|"浏览器内的场景状态"| Sim["作业员、虚拟矿卡、两路镜头"]
```

| 链路 | 现在能跑到哪一步 | 证据 |
| --- | --- | --- |
| Android → IoTDA → STM32 氛围灯 | 车机通过 SDK 下发 `SmartCockpit.AmbientStrip`，固件执行后按原请求编号回执。 | 平板的「车辆已确认」、串口处理日志和灯脚回读。[氛围灯接口与实板记录](docs/ambient-strip.md) |
| Android → IoTDA 设备影子 | 已实现读取 `SmartCockpit` 的温湿度及上报时间。实验固件的传感器采样和属性上报待接入。 | 以本组设备影子里的最新上报为准。车机和 Vue 的两条样例都用于离线验证显示。 |
| CAN 台架 → STM32 氛围灯 | 网页和 CLI 共用台架命令。虚拟模式更新软件中的灯状态，实板模式才经适配器发送 CAN 帧。 | `firmware_confirmed` 表示串口读到了匹配回执，`adapter_accepted` 表示适配器受理。灯效可再目视验证。[台架验收](1-STM32/can-simulator/README.md#验收记录) |
| Vue 开放矿区 | 支持接管作业员、步行、上下车、手动驾驶、四种视角。两路车载镜头随同一辆虚拟矿卡移动。 | 浏览器可复现。Android 虚拟画面联调与真实车况接入待做。[大屏玩法和验收](3-Vue/README.md) |

### CAN 在哪一段

网页送给 Python 的是 JSON，例如 `{"mode":"hardware","state":"on"}`。Python 填好帧 ID、帧类型和载荷，经驱动和 USB 交给转接器。**转接器到 STM32 的 CANH/CANL 才是这次实验的 CAN 总线。** `1ABCDE01#01` 是工具里对扩展帧 ID 和载荷的简写，线上有帧控制、CRC 和 ACK 等内容。这里使用的是编码与解码，CRC 检查传输错误，ACK 表示总线上有节点正确接收，业务执行由固件回执或实物确认。

实验板接收 CAN 或 MQTT 两路氛围灯请求后，都调用同一段灯效逻辑，最终经 GPIO 驱动灯。对照课程版小车时，踏板和转向可从 CAN 到 STM32，云端速度命令可经 HTTPS、IoTDA、MQTT、ESP8266 和 UART 到 STM32。课程版动力输出再用 PWM 和方向引脚控制 TB6612，驱动底盘电机。实验分支的实板验收到氛围灯，浏览器里的驾驶只作用于虚拟矿卡。

## 各组独立配置

| 模块 | 仓库模板 | 本地配置与生效方式 |
| --- | --- | --- |
| STM32 | [`deployment_config.example.h`](1-STM32/include/deployment_config.example.h) | 同目录复制为 `deployment_config.local.h`，填写 Wi-Fi 及设备侧 MQTT 参数。重新编译、烧录。 |
| Android | [`deployment.example.properties`](2-HMI/android/deployment.example.properties) | 同目录复制为 `deployment.local.properties`，填写应用侧地址、区域、项目、实例、设备 ID 和临时凭据。在平板设置导入。 |
| Vue | [`.env.example`](3-Vue/.env.example) | 同目录复制为 `.env.local`，按需设置开发端口和 CAN 台架地址。纯仿真使用默认值即可。 |
| CAN 台架 | [台架运行说明](1-STM32/can-simulator/README.md) | 虚拟模式直接运行。实板模式提供本机 USB-CAN DLL 路径和可选的串口号。 |

仓库共享空模板，本机配置由 Git 忽略。固件二进制和 Flash 备份可能含设备凭据，留在本机。各组使用各自的云资源和硬件。**在同一组内，STM32、Android 和后续的大屏服务都用同一个完整设备 ID 关联这辆实车。**

### 华为云网页配置顺序

第一次部署，从[开通本组实例和创建产品](docs/iotda-console-guide.md#从零开通实例和创建产品)开始，按步骤记录账号归属、产品和设备。已有云资源时，看[配置速查表](docs/iotda-console-guide.md#配置速查)。给平板配置云端连接时，参照[临时凭据的用途、导入与续期](2-HMI/android/README.md#平板导入什么为什么有时限)。

### 查文档和使用 MCP

- 建议把 IoTDA 和 IAM 的「用户指南」「API 参考」「SDK 参考」下载到本机 `docs/dev/`，供本地开发查阅。开通实例和注册设备看用户指南，查请求、响应和 MQTT 主题看 API 参考，选运行环境和鉴权方式看 SDK 参考。写接口前先在 API Explorer 和官方 SDK 搜操作名。Android 已复用 Java SDK，固件沿用 HAL、CMSIS、Paho MQTTPacket 和 coreJSON，选新依赖时先核对芯片资源与 ESP8266 的实际接入方式。 [华为云文档中心](https://support.huaweicloud.com/) · [IoTDA 应用侧 Java SDK](https://support.huaweicloud.com/intl/zh-cn/sdkreference-iothub/iot_10_10002.html)
- **本机 `huawei-iotda`。** 这是开发机上的可选 Codex 工具，脚本需单独取得。已有本机脚本时，用 `codex mcp get huawei-iotda` 检查注册。迁移时先检查脚本里的 `DEPLOYMENT` 路径和已有产品快捷工具指向的 `PRODUCT_ID`，替换成本组配置，再注册、登录。Token 由本机脚本经 Windows DPAPI 保存。 [Codex MCP 配置](https://developers.openai.com/codex/mcp/)

  ```powershell
  $iotdaTools = Join-Path $env:USERPROFILE '.codex\iotda-roma'
  $iotdaServer = Join-Path $iotdaTools 'iotda_api_server.py'
  codex mcp add huawei-iotda -- uv run --script "$iotdaServer"
  uv run --script "$iotdaTools/launch.py" --login
  ```

- 已有 IAM Token 时，可在本机交互运行 `launch.py --set-token`，按提示粘贴。新开会话后用 `tools/list` 看当前 MCP 暴露的工具。本机服务用 `list_apis` 查 SDK 接口目录，`get_api` 看参数，`call_api` 按本组 IAM 权限调用 API。先用 `ShowProduct` 或 `ShowDeviceShadow` 做只读验证。修改物模型用 `ShowProduct` 读全量模型、合并目标修改、`UpdateProduct` 更新并重读核对。给设备下发一次命令用 `CreateCommand`。
- **ROMA Exchange 的 `IOTDA` 资产。** 该云端服务使用自己的接入地址、传输方式和订阅鉴权，按资产页「MCP 资产」「部署信息」配置，再通过该服务的 `tools/list` 核对能力。本机 `huawei-iotda` 直接使用 IAM 和 IoTDA API，独立于 ROMA 订阅。三个项目可以直接按网页配置步骤运行。

## 后续开发怎么协作

查看[开发协作约定](AGENTS.md)和[实验版待办](TODO.md)。[早期三组对齐草图](mode.excalidraw)保留最初的设计讨论，当前实现以本页的[通信架构](#通信架构)为准。

1. **固件组**负责从台架到板端的真实执行，以及传感器采样、单位、上报时间和设备回执。先交串口证据和对应的物模型示例，再接客户端。 [固件开发入口](1-STM32/README.md)
2. **车机组**负责平板交互、车况、控制回读和相机识别。后续车内有线通信先验证平板 USB Host、适配器和同时供电，再约定板端标识与心跳。平板的 GPS 和检测事件可作为独立来源，后续上传到数字孪生服务。 [车机开发入口](2-HMI/README.md)
3. **大屏组**负责开放矿区、运营界面与调度。仿真先验证交互和双路镜头。实车数字孪生用实际车况与任务数据更新车辆模型，保留来源和时间，供监测和调度。 [大屏开发入口](3-Vue/README.md)
4. **跨组接口**在 Issue 写明发起端、接收端、字段名、类型、单位、样例、失败与回读规则。改动时一起核对固件、车机、大屏的受影响代码和验收步骤。先拿一个能跑的最小闭环验证约定，再增加功能。

日常用 `gh issue list --state open` 和 `gh pr list --state open` 查看进展。接任务先用 `gh issue view <编号> --comments` 读需求、讨论和关联 PR。PR 关联 Issue，写清用的分支、设备、测试输入、接收端看到了什么、业务或实物有没有执行，以及日志位置。新源码、配置和文档统一 UTF-8，课件里的 GBK 固件按原编码处理。串口工具和 Codex MCP 可辅助采集日志，验收以实际读到的端口、波特率和输出为准。
