# STM32 固件构建与烧录教程

本教程面向需要把本仓库固件写入战舰板的开发组。流程适用于 Windows、STM32F103ZET6、ST-Link/SWD 和仓库自带的 `flash.ps1`。建议第一次先完成软件构建和 `-WhatIf` 预检查，再进行实际烧录。

SU-03T 语音板使用 UART 升级工具时，请看 [SU-03T 语音板串口升级](su03t-flashing.md)，不要使用本页的 STM32 ST-Link 流程。

## 1. 设备与工具

开始前准备下面的设备和软件。

| 项目 | 要求 |
| --- | --- |
| 目标板 | STM32F103ZET6 战舰板 |
| 下载器 | ST-Link，或兼容 ST-Link 协议的探针 |
| 连接方式 | SWD。至少连接 SWDIO、SWCLK、GND 和目标板参考电压。需要硬件复位时再连接 NRST |
| 编译工具 | CMake 3.20+、Ninja 或 MinGW Make、Arm GNU Toolchain 14.3.Rel1 |
| 烧录工具 | xPack OpenOCD 0.12.0-7，或者 PATH 中可用的 OpenOCD |
| 调试串口 | 板载串口或 USB-TTL，115200、8N1 |

战舰板的 SWD 信号对应关系如下。接线时以板上丝印和硬件手册为准，先确认探针的 `VTref` 电压与目标板供电方案相容。

| ST-Link 信号 | 战舰板信号 | STM32 引脚 |
| --- | --- | --- |
| SWDIO | JTMS/SWDIO | PA13 |
| SWCLK | JTCK/SWCLK | PA14 |
| GND | GND | GND |
| VTref/3.3V 参考 | 目标板参考电压 | 3.3 V 逻辑参考 |
| NRST（可选） | 复位 | NRST |

ST-Link 的 USB 线接开发电脑。目标板应按本组硬件的正常供电方式上电，不能把未知电压直接接到 3.3 V 参考脚。

## 2. 获取代码并打开 PowerShell

在仓库根目录执行：

```powershell
Set-Location D:\Code\STM32
git switch main
git pull --ff-only
Set-Location .\1-STM32
```

如果你在自己的开发分支工作，只需保证分支已经包含目标固件提交，不要为了烧录临时改动协议或引脚映射。

## 3. 安装或检查工具链

项目会按下面的顺序寻找工具。

1. Arm GCC 先看 `STM32_TOOLCHAIN_BIN`，再看 `PATH`，最后自动搜索 `1-STM32/toolchains/` 下的常见目录。
2. OpenOCD 先看 `STM32_OPENOCD`，再看 `PATH`，最后自动搜索 `1-STM32/toolchains/xpack-openocd-*/bin/openocd.exe`。

仓库内已有工具链时，可以直接检查：

```powershell
cmake --version
ninja --version
& .\toolchains\bin\arm-none-eabi-gcc.exe --version
& .\toolchains\xpack-openocd-0.12.0-7\bin\openocd.exe --version
```

如果工具安装在其他位置，在当前 PowerShell 会话中显式指定：

```powershell
$env:STM32_TOOLCHAIN_BIN = 'C:\toolchains\arm-gnu-toolchain\bin'
$env:STM32_OPENOCD = 'C:\tools\openocd\bin\openocd.exe'
```

也可以把 Arm GCC 和 OpenOCD 的目录加入用户 `PATH`。修改环境变量后重新打开 PowerShell。

## 4. 配置本组设备（需要云端时）

只验证本地 CAN 或灯效时，可以跳过这一步。需要 Wi-Fi、MQTT 或 IoTDA 时，在 `1-STM32/` 创建本机配置：

```powershell
Copy-Item .\include\deployment_config.example.h .\include\deployment_config.local.h
notepad .\include\deployment_config.local.h
```

真实设备 ID、Client ID、密码和热点信息只写入本机文件。这个文件已被 Git 忽略，不能提交到仓库。修改配置后必须重新构建，再烧录新生成的 HEX。

## 5. 构建要烧录的固件

### 默认固件

默认固件使用静默监听模式，产物在 `build/`：

```powershell
.\build.ps1
```

### 台架 ACK 固件

当台架上只有 CAN 适配器和 STM32，需要由 STM32 提供总线 ACK 时使用独立的 `build-bench/`：

```powershell
.\build.ps1 -BenchCanAck
```

默认固件和台架 ACK 固件不能混用 HEX。烧录时要传入与构建时相同的选项。

### 自定义构建目录

需要同时保留多份配置或多个实验版本时，给每个版本单独的目录：

```powershell
.\build.ps1 -BuildDir .\build-team-a
```

构建成功后，脚本会打印 `mining_truck.elf`、`mining_truck.hex` 和 `mining_truck.map` 的完整路径。烧录脚本只使用同一构建目录中的 `mining_truck.hex`。

## 6. 烧录前预检查

先执行无设备写入的预检查：

```powershell
.\flash.ps1 -WhatIf
```

预检查会确认固件 HEX 存在、OpenOCD 可定位，并显示将要操作的目标文件。正常输出会类似下面这样：

```text
What if: Performing the operation "Program, verify and reset STM32F103ZET6 via ST-Link/SWD" on target "...\\mining_truck.hex".
```

此命令不会连接探针，也不会修改目标板。若提示 `Firmware not found`，先用与烧录相同的选项重新构建。若提示 OpenOCD 未找到，检查 `STM32_OPENOCD`、PATH 或 `toolchains/xpack-openocd-*` 目录。

## 7. 执行实际烧录

确认探针、目标板和 HEX 文件无误后，在 `1-STM32/` 执行对应命令。

### 默认固件

```powershell
.\flash.ps1
```

### 台架 ACK 固件

```powershell
.\flash.ps1 -BenchCanAck
```

### 自定义构建目录

```powershell
.\flash.ps1 -BuildDir .\build-team-a
```

### 多个 ST-Link

先从 OpenOCD 或探针管理工具取得目标探针序列号，再指定它：

```powershell
.\flash.ps1 -ProbeSerial 0123456789ABCDEF
```

`flash.ps1` 会通过 ST-Link/SWD 对 STM32F103ZET6 执行写入、校验和复位。写入成功后，OpenOCD 返回码应为 0。脚本不会自动切换 CAN、修改云端配置或替换其他组的文件。

## 8. 可选的旧固件备份

当前 `flash.ps1` 的职责是写入、校验和复位，不会自动读取整片 Flash。需要保留板上旧程序时，先使用 STM32CubeProgrammer 的 Read 选项导出，或者使用已安装 OpenOCD 执行等效的读取命令。备份文件只留在本机，因为固件可能包含本组设备配置。

使用 OpenOCD 读取 512 KiB Flash 的示例：

```powershell
$openocd = (Resolve-Path .\toolchains\xpack-openocd-0.12.0-7\bin\openocd.exe).Path
$backup = (Join-Path (Get-Location) 'backup-before-flash.bin').Replace('\', '/')
& $openocd `
  -f interface/stlink.cfg `
  -c 'transport select swd' `
  -f target/stm32f1x.cfg `
  -c "init; halt; dump_image {$backup} 0x08000000 0x80000; reset run; shutdown"
```

读取命令如果因探针占用而失败，先关闭串口调试器、STM32CubeProgrammer 或其他 OpenOCD 进程，再重试。

## 8.1 从一键启动管理大屏烧录

启动本地管理大屏后，在“STM32 固件”卡片中先运行“烧录预检查”。预检查只检查产物、OpenOCD 和命令参数，不会写入芯片。确认 ST-Link、目标板和供电后，再点击“烧录固件”。

大屏每次执行动作时优先选择 `1-STM32/build-bench/mining_truck.hex`，该文件不存在时回退到 `1-STM32/build/mining_truck.hex`。卡片会显示实际烧录目标、烧录中/成功/失败状态、OpenOCD 退出码和完整日志。真实烧录调用 `flash.ps1` 时不带 `-WhatIf`，脚本负责通过 ST-Link/SWD 写入、校验并复位。

大屏不会自动选择 COM 端口，也不会把串口号写入烧录命令。ST-Link 由 OpenOCD 自动发现，需要指定探针时可通过环境变量传入序列号。

管理大屏也支持在启动前设置可选的探针序列号，例如 `$env:STM32_PROBE_SERIAL = 'STLINK_123'`。该值只用于传给 `flash.ps1 -ProbeSerial`，不会把 COM7、COM9 等串口号写死。

## 9. 烧录后的串口验收

烧录完成后打开板载调试串口，参数为 115200、8N1。复位后至少记录下面几类证据：

1. 启动行中出现 `STM32F103ZET6 boot`。
2. CAN 自检出现 `can loopback: ok`。默认固件应显示 `can listen: 500 kbit/s silent`，台架 ACK 固件应显示 `can listen: 500 kbit/s bench ACK`。
3. 每秒心跳持续输出，格式包含 `can_rx`、`ambient_cmds` 和 `last_ambient`。
4. 配置了 IoTDA 时，等待 `cloud: Wi-Fi connected` 和 `cloud: IoTDA online, subscribed`。

建议把串口日志保存到本组验收记录，并写明以下信息：

| 字段 | 记录内容 |
| --- | --- |
| 提交或版本 | `git rev-parse --short HEAD` 的结果 |
| 固件类型 | 默认或台架 ACK |
| HEX 路径 | 实际烧录文件的完整路径 |
| 探针 | ST-Link 型号和序列号（如果可得） |
| 串口 | COM 号、115200、8N1 |
| 结果 | OpenOCD 写入、校验、复位是否成功 |
| 回读 | 启动行、CAN 自检、云端订阅和业务命令结果 |

## 10. 常见问题

### 找不到 `arm-none-eabi-gcc`

确认工具链目录中存在 `arm-none-eabi-gcc.exe`。目录结构可以是 `toolchains/bin/` 或 `toolchains/arm-none-eabi/bin/`。也可以设置 `STM32_TOOLCHAIN_BIN` 后重新运行 `build.ps1`。

### 找不到 `openocd.exe`

确认 `toolchains/xpack-openocd-0.12.0-7/bin/openocd.exe` 存在，或者设置 `STM32_OPENOCD`：

```powershell
$env:STM32_OPENOCD = 'C:\tools\openocd\bin\openocd.exe'
```

### OpenOCD 报无法找到 ST-Link 或目标芯片

检查 ST-Link USB 驱动、SWDIO、SWCLK、GND 和参考电压。关闭占用探针的调试器，再重新执行。需要硬件复位时连接 NRST，并确保探针和板子使用同一目标电压参考。

### 烧录成功但串口没有日志

先核对 USB 串口设备和 COM 号，再确认串口参数是 115200、8N1。检查板载串口跳线是否把 USART1 的 PA9 接到板载 CH340 RX。串口没有日志时，先按复位键观察是否出现启动行。

### 云端没有上线

先确认串口已经出现启动日志，再核对 `deployment_config.local.h` 中的热点、设备 ID、MQTT 主机、端口、Client ID 和密码。修改后必须重新构建并重新烧录，旧 HEX 不会自动更新配置。

### 烧录后行为与预期固件不一致

检查构建和烧录是否使用同一组参数。默认固件使用 `build/`，台架 ACK 固件使用 `build-bench/`，自定义目录必须在两个命令中都传入相同的 `-BuildDir`。

## 11. 最小可复现流程

下面的命令可以作为其他组的首次验证清单：

```powershell
Set-Location D:\Code\STM32\1-STM32
.\build.ps1
.\flash.ps1 -WhatIf
# 确认探针和目标板后再执行
.\flash.ps1
```

完成上述流程后，再按照本组任务接入 CAN、IoTDA、传感器或其他外设。每次换固件都重新记录提交号、HEX 路径和串口回读，避免把旧日志当成新版本的实物证据。
