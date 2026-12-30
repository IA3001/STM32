# 智慧矿卡 · 实验工程

固件、Android 车机和 Vue 大屏在同一个仓库开发。各组可以用自己的战舰板、平板、网络和华为云 IoTDA 资源独立运行，协作时共享物模型、命令和验收方法。先用本地样例和仿真跑通自己的模块，再接本组的云端与硬件。

日常开发使用默认分支 `main`。`v0.1` 保留实验版里程碑，`course-archive` 标签保留课程版联调工程。对照老师的资料时，实验版的 `AmbientStrip` 控制氛围灯，课程版的 `Light` 控制车灯。

已经克隆过仓库且本机尚无 `main` 时，先运行 `git fetch origin`，再运行 `git switch --track origin/main`。

## 本机一键入口

根目录只保留四个日常入口。`START-ALL.ps1` 默认重新构建 1-STM32、2-HMI 和 3-Vue，启动孪生服务与大屏，并按参数烧录 STM32。`STOP-ALL.ps1` 关闭本项目管理的端口和进程。`LOGIN-MCP.ps1` 从根目录 `.env` 登录华为云 MCP，`UPDATE-TABLET-CREDENTIALS.ps1` 刷新并上传平板临时凭据。

```powershell
.\START-ALL.ps1
.\STOP-ALL.ps1
.\LOGIN-MCP.ps1
.\UPDATE-TABLET-CREDENTIALS.ps1
```

各子系统只保留 `START.ps1` 和 `STOP.ps1` 作为一键入口。底层 `build.ps1`、`flash.ps1`、`test.ps1` 和 Android 的 `gradlew.bat` 仍由这些入口调用。项目便捷 `.bat` 文件已删除，供应商资料中的历史 `.bat` 文件未改动。

## 从哪里开始

如果需要区分“本地模拟成功”和“真实设备执行成功”，先看[虚拟和现实链路说明](docs/virtual-real-chain.md)。

| 入口 | 负责什么 | 第一次运行 |
| --- | --- | --- |
| [1-STM32](1-STM32/README.md) | 战舰板固件、外设自治、CAN 控制帧与设备侧 IoTDA | 先装工具链，跑宿主测试并构建固件；软件回归不烧录。需要写入实板时，按 [STM32 烧录教程](docs/firmware-flashing.md) 操作。 |
| [2-HMI](2-HMI/README.md) | Android 车况、车辆控制、三场景 ONNX 和孪生上报 | 在 Android Studio 打开 `2-HMI/android/`，用 JDK 17 和 Android SDK 36 构建；先用离线样例。 |
| [3-Vue](3-Vue/README.md) | 矿区仿真、两车遥测、电子围栏与调度 | 先在 `3-Vue/twin-server/` 运行 `uv run --locked twin-server --mode mock`，再从 `3-Vue/` 启动大屏；单独启动大屏可离线仿真。 |
| [CAN 测试工具](1-STM32/can-simulator/README.md) | 从 CLI 或浏览器发送氛围灯、动力、蜂鸣器、装卸/告警与限速帧并查看回执 | 安装 `uv` 后，先运行[虚拟模式的 CLI 演示](1-STM32/can-simulator/README.md#虚拟模式)。 |
| [跨端协议契约](docs/smartmine-contract.md) | IoTDA 物模型、CAN 扩展帧、孪生服务 REST 与 WebSocket、引脚分配和错误码的唯一事实来源 | 接 #3–#9 的任务前先读[按任务取用](docs/smartmine-contract.md#13-按任务取用)。改完契约运行 `python -I tools/check_contract.py`。 |

## 小组成果与演练

车机的「驾驶视觉」可以按场景切换第二组 YOLO11 与基线权重。大屏以开放矿区为当前模拟与调度演示入口，使用第三组车模展示仿真辅车。历史北采区独立脚本演练已退役。[成果来源与历史验收](docs/team-integration.md)

## v0.2 回归与现场验收

[#10 软件回归记录、构建产物清单和手动验收表](docs/t9-regression.txt) 可供报告引用。先走宿主测试、离线样例和本机 Mock；ST-Link、真实 CAN、电机、传感器、IoTDA 和真机相机须另行现场采证。不要把旧记录或 Mock 回执当作本轮实物结果。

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
    Bench["CAN 测试网页"] <-->|"本机 HTTP / JSON"| Python["CAN 测试工具"]
    Python -->|"ControlCAN.dll / USB"| Adapter["USB-CAN 转接器"]
    Adapter -->|"CANH / CANL · CAN 帧"| STM
    World["Vue 调度大屏"] <-->|"同源 REST / WebSocket"| Twin["本机孪生服务"]
    HMI -->|"HTTP · 心跳、视觉事件"| Twin
    Twin -.->|"仅 live · 查询影子、代理命令"| IoTDA
    World -->|"本机驾驶、巡航、围栏"| Sim["矿区三维场景"]
```

| 链路 | 现在能跑到哪一步 | 证据 |
| --- | --- | --- |
| Android → IoTDA → STM32 氛围灯 | 车机通过 SDK 下发 `SmartCockpit.AmbientStrip`，固件执行后按原请求编号回执。 | 平板的「车辆已确认」、串口处理日志和灯脚回读。[氛围灯接口与实板记录](docs/ambient-strip.md) |
| Android → IoTDA 设备影子 | 读取 `SmartCockpit` 车况属性及上报时间；v0.2 固件首次有效采样前省略温湿度。 | 现场以本组最新设备影子为准。车机和 Vue 的离线读数不是设备影子。 |
| CAN 测试工具 → STM32 | CLI 和网页共用四条扩展帧；虚拟模式不向适配器发送，实板模式才接总线。 | `firmware_confirmed` 是匹配的串口执行回执；`adapter_accepted` 仅是适配器受理。[CAN 验收](1-STM32/can-simulator/README.md#验收记录) |
| Vue → 孪生服务，Android → 孪生服务 | 大屏展示两车遥测、任务、围栏和告警；车机上报心跳及事件。默认 `mock` 不访问云端，`live` 由现场单独启用。 | [大屏启动与验收](3-Vue/README.md)；大屏内的驾驶和巡航不直接驱动实车。 |

### CAN 在哪一段

网页送给 Python 的是 JSON，例如 `{"mode":"hardware","state":"on"}`。Python 填好帧 ID、帧类型和载荷，经驱动和 USB 交给转接器。**转接器到 STM32 的 CANH/CANL 才是这次实验的 CAN 总线。** `1ABCDE01#01` 是工具里对扩展帧 ID 和载荷的简写，线上有帧控制、CRC 和 ACK 等内容。这里使用的是编码与解码，CRC 检查传输错误，ACK 表示总线上有节点正确接收，业务执行由固件回执或实物确认。

实验板接收 CAN 或 MQTT 两路氛围灯请求后，都调用同一段灯效逻辑，最终经 GPIO 驱动灯。`main` 的实板验收到氛围灯，浏览器里的驾驶作用于虚拟矿卡。课程版的小车动力链路见[联调笔记中的 CAN 对照](notes/智慧矿卡_联调经验.md#4-can-在哪里)。v0.2 新增的动力、风扇、传感器和孪生调度的接口字段，以[跨端协议契约](docs/smartmine-contract.md)为准。

## 各组独立配置

| 模块 | 仓库模板 | 本地配置与生效方式 |
| --- | --- | --- |
| STM32 | [`deployment_config.example.h`](1-STM32/include/deployment_config.example.h) | 同目录复制为 `deployment_config.local.h`，填写 Wi-Fi 及设备侧 MQTT 参数。重新编译、烧录。 |
| Android | [`deployment.example.properties`](2-HMI/android/deployment.example.properties) | 同目录复制为 `deployment.local.properties`，填写应用侧地址、区域、项目、实例、设备 ID 和临时凭据。在平板设置导入。 |
| Vue | [`.env.example`](3-Vue/.env.example) | 可复制为 `.env.local` 设置开发端口和 CAN 测试工具入口，纯仿真可不配置。 |
| 孪生服务 | [`config.example.toml`](3-Vue/twin-server/config.example.toml) | `mock` 不需要配置。现场 `live` 模式才复制为 `config.local.toml` 并填写本组 IoTDA 信息。 |
| CAN 测试工具 | [CAN 运行说明](1-STM32/can-simulator/README.md) | 虚拟模式直接运行。实板模式提供本机 USB-CAN DLL 路径和可选的串口号。 |

仓库共享空模板，本机配置由 Git 忽略。固件二进制和 Flash 备份可能含设备凭据，留在本机。各组使用各自的云资源和硬件。**在同一组内，STM32、Android 和后续的大屏服务都用同一个完整设备 ID 关联这辆实车。**

### 华为云网页配置顺序

第一次部署，从[开通本组实例和创建产品](docs/iotda-console-guide.md#从零开通实例和创建产品)开始，按步骤记录账号归属、产品和设备。已有云资源时，看[配置速查表](docs/iotda-console-guide.md#配置速查)。给平板配置云端连接时，参照[临时凭据的用途、导入与续期](2-HMI/android/README.md#平板导入什么为什么有时限)。

### 查文档和使用 MCP

- 将 IoTDA 和 IAM 的离线手册放在本机 `docs/dev/`。按[联调笔记](notes/智慧矿卡_联调经验.md#2-先把官方文档和-sdk-找齐)查控制台步骤、API 和现有 SDK。
- 三端部署按[华为云控制台指南](docs/iotda-console-guide.md)操作即可。开发时需要用 MCP 查接口或管理物模型，再按[本机 MCP 和 ROMA 订阅说明](notes/智慧矿卡_联调经验.md#3-华为云-mcp-怎么配能做什么)选择接入方式。仓库可复用的串口与 IoTDA MCP 分享包见 [docs/mcp/](docs/mcp/README.md)。

## 后续开发怎么协作

查看[贡献与协作开发指南](CONTRIBUTING.md)、[开发协作约定](AGENTS.md)、[多小组并行增量开发规范](docs/development-workflow.md)和[实验版待办](TODO.md)。[早期三组对齐草图](mode.excalidraw)保留最初的设计讨论，当前实现以本页的[通信架构](#通信架构)为准。

1. **固件组**负责从 CAN 测试工具到板端的真实执行，以及传感器采样、单位、上报时间和设备回执。先交串口证据和对应的物模型示例，再接客户端。 [固件开发入口](1-STM32/README.md)
2. **车机组**负责平板交互、车况、控制回读和相机识别。后续车内有线通信先验证平板 USB Host、适配器和同时供电，再约定板端标识与心跳。平板的 GPS 和检测事件可作为独立来源，后续上传到数字孪生服务。 [车机开发入口](2-HMI/README.md)
3. **大屏组**负责开放矿区、运营界面与调度。仿真先验证交互和双路镜头。实车数字孪生用实际车况与任务数据更新车辆模型，保留来源和时间，供监测和调度。 [大屏开发入口](3-Vue/README.md)
4. **跨组接口**在 Issue 写明发起端、接收端、字段名、类型、单位、样例、失败与回读规则。改动时一起核对固件、车机、大屏的受影响代码和验收步骤。先拿一个能跑的最小闭环验证约定，再增加功能。

日常用 `gh issue list --state open` 和 `gh pr list --state open` 查看进展。接任务先用 `gh issue view <编号> --comments` 读需求、讨论和关联 PR。PR 关联 Issue，写清用的分支、设备、测试输入、接收端看到了什么、业务或实物有没有执行，以及日志位置。新源码、配置和文档统一 UTF-8，课件里的 GBK 固件按原编码处理。串口工具和 Codex MCP 可辅助采集日志，验收以实际读到的端口、波特率和输出为准。\n
