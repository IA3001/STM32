# STM32 实验固件

本模块负责战舰板上的真实执行、CAN 收帧和 IoTDA 设备侧通信。目标芯片为 **STM32F103ZET6（LQFP144）**。启动文件使用 ST 的 `startup_stm32f103xe.s`，链接文件按 512 KiB 内部 Flash 和 64 KiB SRAM 配置。型号由原 Keil 工程的 `STM32F103ZE` 和战舰 V4+ 硬件手册交叉确认。 [总项目与三端通信](../README.md) · [跨端协议契约](../docs/smartmine-contract.md)

## 第一次上手

1. [安装本机工具链](#安装工具链)，先跑[宿主测试](#宿主测试)，再[构建固件](#构建)，确认 ELF、HEX 和 MAP 均生成，Flash / RAM 未超限。软件回归不需要烧录或云配置。
2. 烧录、真实 CAN、外设和云联动仅由现场人员按[烧录教程](../docs/firmware-flashing.md)和[实物 CAN 测试步骤](#实物-can-测试)在授权设备上验收，并分别记录串口、波形及实物证据。

## 模块与通信

```text
CAN 测试工具 → USB-CAN → CAN1 ────────────┐
IoTDA ↔ MQTT ↔ ESP8266 ↔ USART3 ─────┴→ TruckCore → HardwarePort → AmbientLight → GPIO
                                           ├→ USART1 心跳
                                           └→ MQTT 命令回执和属性快照
```

| 模块 | 职责 |
| --- | --- |
| [`main.cpp`](src/main.cpp) | 初始化时钟和调试串口，推进核心，连接 `BoardPort` 与现有 HAL 适配器。 |
| [`TruckCore`](core/truck_core.hpp) · [`HardwarePort`](core/hardware_port.hpp) | 同一份 C++17 核心用于宿主与固件；接收时间、传感器读数、CAN、MQTT 和订阅状态，输出执行器快照、回执、上报和心跳。不依赖 HAL/CMSIS。 |
| [`can_bus.cpp`](src/can_bus.cpp) | 使用 HAL 初始化 CAN1、执行静默内回环自检，并从接收 FIFO 取帧。 |
| [`ambient_light.cpp`](src/ambient_light.cpp) | 管理五对 GPIO 灯脚与灯效。接收核心输出的全灭、流水或告警常亮状态。 |
| [`motor_drive.cpp`](src/motor_drive.cpp) | TB6612 双轮底盘：PB6/PB7 接 TIM4_CH1/CH2 PWM（20 kHz、100 档），PC0/PC1、PC3/PC4 方向脚；上电先拉低防抽动。 |
| [`fan_pwm.cpp`](src/fan_pwm.cpp) | 散热风扇：PA0 接 TIM2_CH1 PWM，PA6/PA7 作第二片 TB6612 的方向脚（GPIO）。 |
| [`function_lamps.cpp`](src/function_lamps.cpp) | 五路功能灯（PA5/PC5/PB1/PB2/PF11）低电平点亮，按 `LampMask` 位映射。 |
| [`dht11_sensor.cpp`](src/dht11_sensor.cpp) | PG11 DHT11 非阻塞采样：EXTI 边沿中断捕捉脉宽、DWT 微秒计时，校验失败交 `valid=false`。 |
| [`light_sensor.cpp`](src/light_sensor.cpp) | PF8（ADC3_IN6）非阻塞轮询，10 次采样取均值换算 `LightPct`。 |
| [`beeper.cpp`](src/beeper.cpp) · [`voice_uart.cpp`](src/voice_uart.cpp) | PB8 蜂鸣器高电平输出；USART2（PA2/PA3）9600 8N1 SU-03T 命令结果反馈，非阻塞发送。 |
| [`iotda_link.cpp`](src/iotda_link.cpp) | 通过 USART3 向 ESP8266 发 AT 指令并处理 MQTT 连接、订阅、属性上报和回执，复用 Paho MQTTPacket。 |
| [`device_logic.cpp`](src/device_logic.cpp) | 外设同步纯逻辑（DHT11 位/校验解码、光敏换算、灯位与 TB6612 映射、PWM 时基、命令日志），宿主 CTest 直接编译。 |
| [`commands.cpp`](core/commands.cpp) · [`can_protocol.cpp`](core/can_protocol.cpp) | 按[契约 2–3 节](../docs/smartmine-contract.md#2-iotda-物模型smartcockpit)校验五条 MQTT 命令、序列化回执、编解码三条扩展 CAN 业务帧。 |
| [HAL 配置](include/stm32f1xx_hal_conf.h) · [链接脚本](cmake/stm32f103zet6.ld) | 记录启用的 HAL 模块和目标芯片的存储布局。 |

CAN 收帧只提供 ID、帧类型、长度和载荷，灯怎么动作取决于本项目的约定。USART1 用来观察固件处理结果。课程版的 PWM 电机控制可按[总项目说明](../README.md#can-在哪一段)对照。

## 安装工具链

每组在自己的 Windows 电脑上安装一次。`toolchains/` 放本机安装文件，由 Git 忽略，构建脚本使用已有的工具。

1. 安装 CMake 3.20+ 和 Ninja。重新打开 PowerShell 后，确认能运行 `cmake --version` 和 `ninja --version`。 [CMake 下载](https://cmake.org/download/) · [Ninja 下载](https://github.com/ninja-build/ninja/releases)
2. 下载 Windows x64 的 `arm-none-eabi` 工具链，项目已验证 **14.3.Rel1**。将压缩包中的 `bin`、`lib` 等目录一起解压到 `1-STM32/toolchains/`，确认 `toolchains/bin/arm-none-eabi-gcc.exe` 或 `toolchains/arm-none-eabi/bin/arm-none-eabi-gcc.exe` 存在。构建脚本会自动识别这两种目录结构，也可将工具链的 `bin` 加到 `PATH`，或用 `STM32_TOOLCHAIN_BIN` 指定 `bin` 的完整路径。 [Arm GNU Toolchain 下载](https://developer.arm.com/downloads/-/arm-gnu-toolchain-downloads)
3. 烧录用 xPack OpenOCD。将已验证的 **0.12.0-7** Windows x64 版解压到 `1-STM32/toolchains/`，保留 `xpack-openocd-0.12.0-7` 目录，确认其中有 `bin/openocd.exe`。已有 OpenOCD 时，也可将它加到 `PATH`，或用 `STM32_OPENOCD` 指定 `openocd.exe` 的完整路径。 [OpenOCD 0.12.0-7 下载](https://github.com/xpack-dev-tools/openocd-xpack/releases/tag/v0.12.0-7)

## 构建

实验固件通过 CMake 调用 Arm GNU Toolchain，以 C++17 编译并链接 STM32CubeF1 HAL、CMSIS 和 STM32F103ZET6 启动文件。Windows 下在 `1-STM32/` 执行：

```powershell
.\build.ps1
```

也可以用 `.\build.bat`，参数相同。固件以 500 kbit/s 正常模式参与 CAN 总线并提供 ACK，产物位于 `build/`。可用 `-BuildDir` 指定构建目录。脚本会输出 ELF、HEX 和 MAP 的实际路径。

手动运行 CMake 时，把 Arm 工具链的 `bin` 加到当前终端的 `PATH`，在 `1-STM32/` 执行。

```powershell
cmake -S . -B build -G Ninja -DCMAKE_TOOLCHAIN_FILE=cmake/arm-none-eabi.cmake -DCMAKE_BUILD_TYPE=MinSizeRel
cmake --build build
```

首次构建会从 GitHub 获取固定版本的 STM32CubeF1、CMSIS 设备支持、HAL 和 Paho MQTTPacket。Windows 上也可使用已加入 `PATH` 的 `mingw32-make`，手动首次配置时指定 `-G "MinGW Makefiles"`。

移动工作树或工具链后，用新构建目录重新生成 CMake 缓存。如果工具链打不开含中文的路径，把仓库放到全英文路径再编译。

普通固件沿用原有台架控制。需要现场驾驶与大屏交接时，按[实车控制权交接](../docs/issue-80-drive-handoff.md#部署)构建专用固件并配置 TLS MQTT。

## SU-03T 本地 SDK 工具链与烧录

SU-03T 使用独立的 Andes NDS32 工具链和通用 SDK。两者都需要在每台开发机上单独部署，由 Git 忽略，不提交二进制文件。工具链放在本目录的 `toolchains/Andestech/`，SDK 放在本目录的 `local/uni_hb_m_solution/`。

SDK 的目录结构需要保持如下形式：

```text
1-STM32/
  local/
    uni_hb_m_solution/
      unione_lite_app_hb_m/
        build.sh
        build/
        tools/scripts/custom_config.json
      image_demo/Hummingbird-M-Update-Tool/
        UniOneUpdateTool.exe
```

从厂家下载 SDK 后，把整个 `uni_hb_m_solution` 目录解压或复制到 `1-STM32/local/`。构建前可以检查：

```powershell
Test-Path .\local\uni_hb_m_solution\unione_lite_app_hb_m\build.sh
Test-Path .\local\uni_hb_m_solution\unione_lite_app_hb_m\tools\scripts\custom_config.json
```

准备 WSL、Python 2、32 位运行库和 Andes 工具链：

```powershell
.\setup-nds32-toolchain.ps1
```

本地编译语音板固件：

```powershell
Set-Location D:\Code\STM32\1-STM32
.\build_su03t.ps1 -WhatIf
.\build_su03t.ps1
```

默认只编译 release UART update 固件，并保留中间目标文件供后续增量编译。需要从头编译时加上 `-Clean`，需要同时生成 release 和 debug 时使用 `-Configuration Both`。编译产物位于 `local/uni_hb_m_solution/unione_lite_app_hb_m/output/uni_app_release_update.bin`。使用本目录的语音板烧录入口：

```powershell
Set-Location 1-STM32
.\flash_su03t.ps1 -WhatIf
.\flash_su03t.ps1
```

`flash.ps1` 仍然用于 STM32 战舰板的 ST-Link 烧录，`flash_su03t.ps1` 用于 SU-03T 的 UART 升级。
烧录日志写入本目录的 `artifacts/su03t-flash/`，与本机 SDK 和工具链一样由 Git 忽略。

## 宿主测试

在 `1-STM32/` 用本机 C++17 编译器运行 `test.bat` 或 `test.ps1`，无需 Arm 工具链、下载依赖、真实串口或云配置。MinGW 手动命令：

```powershell
cmake -S tests -B build-host -G "MinGW Makefiles"
cmake --build build-host
ctest --test-dir build-host --output-on-failure
```

CTest 默认运行九个目标。`safety_lock`、`edge_rules`、`mqtt_commands`、`property_report` 和 `can_frames` 从硬件端口验证核心状态及报文。`device_sync` 覆盖传感器换算和输出映射。`motor_drive`、`light_sensor` 和 `dht11_sensor` 用宿主 HAL 模型执行生产驱动，覆盖 TIM4 启动失败、PWM 实际撤除与逐轮换向、SysTick 到期停机、ADC 超时和恢复，以及 DHT11 跨周期计数器回绕的帧解码与超时。

完整验收再用固件构建已准备好的 Paho 源加入第十个目标 `iotda_link`，从模拟串口注入真实 MQTT 报文并断言输出。测试覆盖忙时停机、PUBACK 与原 `request_id` 回执的次序、队列满或超时后的重连和 keepalive。配置命令如下，在 `1-STM32/` 执行后重跑构建和 CTest。

```powershell
cmake -S tests -B build-host -G "MinGW Makefiles" -DSMARTMINE_TEST_PAHO_SOURCE_DIR="$PWD/build/_deps/paho_packet-src"
```

## 烧录

完整的接线、工具安装、构建选择、预检查、烧录、串口验收和故障排查见[STM32 固件构建与烧录教程](../docs/firmware-flashing.md)。

将 ST-Link 接到战舰板的 SWD 接口。给主板供电，确认本次烧录的板子和探针。v0.2 起的动力控制见[跨端协议契约](../docs/smartmine-contract.md)。在 `1-STM32/` 执行：

```powershell
.\flash.ps1 -WhatIf
.\flash.ps1
```

`-WhatIf` 会检查固件路径和 OpenOCD 能否找到。执行 `flash.ps1` 或 `flash.bat` 后，OpenOCD 才通过 ST-Link/SWD 烧录、校验并复位。使用自定义构建目录时，烧录传入与构建相同的 `-BuildDir`。电脑接了多只 ST-Link 时，用 `-ProbeSerial` 指定目标探针。

## 配置 IoTDA

验收旧氛围灯可只配置 `SmartCockpit.AmbientStrip`；验收全量回执和属性时，按契约配置完整 `SmartCockpit` 服务。各组在 `1-STM32/` 从模板创建本机配置，已有配置时直接编辑 `include/deployment_config.local.h`。 [查设备侧 MQTT 地址与端口](../docs/iotda-console-guide.md#找区域实例和接入地址) · [查设备 ID、Client ID 和连接密码](../docs/iotda-console-guide.md#配产品并注册设备)

```powershell
Copy-Item include/deployment_config.example.h include/deployment_config.local.h
```

| 配置项 | 填写内容 |
| --- | --- |
| `DEPLOY_WIFI_SSID`、`DEPLOY_WIFI_PASSWORD` | 本组 2.4 GHz 热点的名称和密码 |
| `DEPLOY_MQTT_HOST`、`DEPLOY_MQTT_PORT` | 本组 IoTDA 实例的设备侧 MQTT 地址和端口，填写纯主机名。普通台架使用 TCP 1883，受控驾驶专用固件使用 TLS 8883。专用构建检测到仍沿用 1883 时会自动改用 8883 |
| `DEPLOY_IOTDA_DEVICE_ID` | IoTDA 设备 ID，与本组车机的目标设备一致 |
| `DEPLOY_MQTT_CLIENT_ID`、`DEPLOY_MQTT_PASSWORD` | 该设备的 MQTT Client ID 和连接密码，MQTT 用户名使用设备 ID |

固件构建时读取 `.local.h`，修改配置后重新构建、烧录。Git 忽略 `.local.h`。编译产物和 Flash 备份也应留在本机，因为其中可能有凭据。只验收 CAN 和本地灯效时，可跳过创建 `.local.h`。字符串里的双引号写成 `\"`，反斜杠写成 `\\`。

战舰板上 ESP8266 使用 USART3，`PB10` 是 TX，`PB11` 是 RX，串口为 115200、8N1。`PA4` 连接模块复位。烧录后通过板载调试串口 USART1 查看 `cloud: Wi-Fi connected` 和 `cloud: IoTDA online, subscribed`。固件会尝试重连。产品物模型和云端验收见[氛围灯控制接口](../docs/ambient-strip.md)。

- 看不到 Wi-Fi 连接时，先核对本组热点、密码和板载模组串口。Wi-Fi 已连但 MQTT 未订阅时，核对设备侧地址、端口、完整设备 ID 和认证信息。
- 已订阅时，用车机下发关灯、开灯，同时看 `cloud: ambient off` / `cloud: ambient on` 和车机回执。已订阅时固件立即发布一次属性快照，在线以 1000 ms 为目标间隔上报（QoS 0）。串口忙时延后生成快照，优先发送 ACK、命令回执和保活包。`Temp` 和 `Humi` 在首次有效采样前省略，其余属性来自 DHT11（PG11）、光敏（PF8 ADC3）、核心状态与订阅状态。其他四条命令执行/拒绝时串口输出 `cloud: <命令名> command executed/rejected`。不发送 `event_time`。

USART3 中断发送队列中的固定长度缓存，TX 超时为 110 ms，主循环可继续处理 CAN 和本地输出。收到 QoS 1 命令时先排队 PUBACK，随后执行命令并以同一 `request_id` 排队业务回执。队列满、发送失败或超时时，已经解码的命令按本地规则执行，未发完的包随连接复位清理。

## CAN 和氛围灯

[氛围灯云端接口](../docs/ambient-strip.md)定义了 MQTT 命令和回执。MQTT 和 CAN 共用 `TruckCore`。[CAN 模拟器](can-simulator/README.md)提供 CLI 和网页，实物模式使用下面的 CAN 测试帧。

主循环每轮最多从 CAN1 收四帧，再推进氛围灯和串口心跳。灯效用 `HAL_GetTick()` 计时，串口心跳用中断发送，两者都不用 `HAL_Delay()`。

- **CAN1** 使用战舰 V4+ 的 8 MHz 外部晶振，`PA11` 为 RX，`PA12` 为 TX。上电先在 CAN 控制器内部用回环校验测试帧的 ID 和数据，然后进入 **500 kbit/s 正常模式**。如果外部晶振启动失败，保留串口和灯效，串口会报告 CAN 已停用。
- **氛围灯** 由固件自动播放。五对灯按 `PC2/PF0`、`PF12/PF1`、`PF15/PF2`、`PF14/PF3`、`PF13/PF4` 正向点亮，全灭一拍后反向点亮，再全灭一拍。每拍 83 ms，GPIO 低电平点亮。

### 实物 CAN 测试

v0.2 的动力控制和三条 CAN 帧见[跨端协议契约](../docs/smartmine-contract.md)。将战舰板的 P9 跳线切到 CAN 收发器侧。把 CANH、CANL 和参考地接到独立测试总线，总线两端各使用 120 Ω 终端。普通固件在只有 USB-CAN 和 STM32 的两节点总线上即可提供 ACK。更新代码后重新构建并烧录 `build/mining_truck.hex`。复位时串口会显示 `can listen: 500 kbit/s normal`。

发送 **扩展数据帧**，ID 填 `1ABCDE01`（十六进制），DLC 填 `1`。先单发 `00`，确认五对灯全灭，再单发 `01`，确认流水灯从第一对重新开始。重复发送当前状态的命令不会改变灯效进度。未知 ID、标准帧、远程帧、错误长度和非法载荷只计入 `can_rx`。有效 `1ABCDE02`、`1ABCDE03` 通过已接入 HAL 的 `TruckCore` 执行动力、动作和限速，与 MQTT 共用状态机和安全联锁。 [CAN 测试工具 CLI 和网页](can-simulator/README.md)

每个外设的非阻塞驱动在主循环内推进：DHT11 2000 ms 周期、光敏每约 100 ms 取一次原始样本并聚合 10 次、蜂鸣器按核心 200/300 ms 脉冲、语音串口发送队列逐字节送出。主循环不使用 `HAL_Delay()`。

每秒输出当前心跳和两种兼容格式。新心跳包含 `buzzer_cmds`、`buzzer_enabled`、`buzzer_active` 和 `buzzer_alarm_active`。早期工具可继续读取只有 `last_ambient` 的短行或带 `motor_cmds`、`actuator_cmds`、`last_frame` 的 v0.2 行。如果 `can_rx` 有变化而对应命令计数没变化，核对帧格式、ID、DLC 和数据。执行确认以串口回读和现场观察为准。

受控驾驶台架 #112 在停车锁定且空闲时用 `ActuatorAction(IDLE, true)` 测试蜂鸣和五对灯。测试期间拒绝动力解锁，`IDLE, false` 结束测试并恢复氛围灯。真实 `ALARM` 触发后，普通解除会被拒绝，需安全员按[受控驾驶流程](../docs/issue-80-drive-handoff.md)处理。

蜂鸣器单独启停使用 `1ABCDE04#01` 和 `1ABCDE04#00`，与 MQTT `BuzzerControl` 共用手动请求。告警请求优先。云端联调前，更新 IoTDA 产品模型中的[蜂鸣器命令和三个状态属性](../docs/smartmine-contract.md#211-buzzercontrol)。

## 实板验证

战舰板 P4 跳线将 USART1 的 `PA9` 接到板载 CH340 的 RX。用串口终端以 **115200、8N1** 打开板载串口（本机为 COM7），复位后应看到：

```text
STM32F103ZET6 boot
can loopback: ok
can listen: 500 kbit/s silent
heartbeat can_rx=0 ambient_cmds=0 last_ambient=none
```

随后每秒输出自启动以来进入主循环的 CAN 帧数。启动自检帧在进入主循环前已读走。

以下是 v0.1 的历史记录，不是 #3 的新实板验证。通过 ST-Link V2 烧录并校验，在板上用静默内回环向主循环送入七帧。COM7 确认五条无关或格式错误的帧只增加收帧计数，两条有效命令分别被记录为 `1ABCDE01#00` 和 `1ABCDE01#01`。SWD 回读确认灯脚在关灯后持续全灭，开灯后恢复流水。用户已确认自动流水灯的实物效果。

以下是早期监听固件的外部 CAN 实板记录。Windows 用 `usbser.inf` 识别 CAN_LIN_Tool（本机 COM9）。用老师模拟器附带的 64 位 `ControlCAN.dll` 打开设备类型 `4`、通道 `0`，以 500 kbit/s 单发两条测试帧。台架测试期间通过 SWD 暂时将 CAN1 切到正常模式以提供 ACK。COM7 先报告 `can_rx=1 ambient_cmds=1 last_ambient=1ABCDE01#00`，再报告 `can_rx=2 ambient_cmds=2 last_ambient=1ABCDE01#01`。SWD 确认首次发帧后灯脚全灭，第二次发帧后恢复轮换。测试结束复位回静默监听，Flash 中的固件还是原来的监听版本。

## 外设接入与验证备注（#6）

- 外设驱动按[契约 5 节](../docs/smartmine-contract.md#5-硬件接线与引脚映射)接线：车轮 PB6/PB7（TIM4_CH1/CH2）+ PC0/PC1/PC3/PC4，风扇 PA0（TIM2_CH1）+ PA6/PA7，功能灯 PA5/PC5/PB1/PB2/PF11 低电平点亮，DHT11 PG11，光敏 PF8（ADC3_IN6），蜂鸣器 PB8 高电平响，语音 USART2 PA2/PA3。`BoardPort::applyOutputs` 只转交核心输出，极性、占空比和上电安全初始化都在 HAL 驱动内。
- 8 MHz 系统时钟下 TIM2/TIM4 用 `PSC=3、ARR=99` 得 20 kHz；若改为 72 MHz PLL，`device_logic` 的 `pwmTimerParams` 会自动按 PCLK 重算，但同步改时钟需同时重算 CAN 位时序和串口波特率。
- DHT11 用 PG11 EXTI 边沿中断和 DWT 周期计数器采脉宽，采样期间不改写其他 EXTI 线。DHT11 首次有效采样前仍省略 `Temp` 和 `Humi`。光敏 ADC3 仅在启动阶段调用 HAL 校准，周期转换用 EOC 轮询，超时后跨轮恢复。
- `safeState()` 在 `HAL_Init()` 前拉低车轮脚。TIM4 启动失败时保留动力锁定和锁定灯，MQTT 解锁或运动回 `result_code=2`，CAN 解锁帧不计入已执行。换向时先把该路 PWM 脚切成低电平 GPIO，两次毫秒节拍后才允许恢复该路 PWM。最高优先级的 SysTick 在核心运动期限前预留 1 ms 撤动力，重新输出需要仍在期限内的有效运动指令。
- 现场验收需用示波器同时观察 PWM 与方向脚，核对上电电平、双轮独立换向及通信压力下的 PWM 关断时点。传感器实测、烧录、实车动力、真实 CAN 和真实 IoTDA 也留待现场验收。
