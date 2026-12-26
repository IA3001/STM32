# STM32 实验固件

目标芯片为 **STM32F103ZET6（LQFP144）**。启动文件使用 ST 的 `startup_stm32f103xe.s`，链接文件按 512 KiB 内部 Flash 和 64 KiB SRAM 配置。型号由原 Keil 工程的 `STM32F103ZE` 和战舰 V4+ 硬件手册交叉确认。

## 构建

实验固件通过 CMake 调用 Arm GNU Toolchain，以 C++17 编译并链接 STM32CubeF1 HAL、CMSIS 和 STM32F103ZET6 启动文件。Windows 下在 `1-STM32/` 执行：

```powershell
.\build.ps1
.\build.ps1 -BenchCanAck
```

也可以用 `.\build.bat`，参数相同。默认生成静默监听版本，`-BenchCanAck` 生成独立的台架 ACK 版本。脚本会输出 ELF、HEX 和 MAP 的实际路径。可用 `-BuildDir` 指定构建目录，首次配置会选用 PATH 里的 Ninja 或 MinGW Make。若 Arm 工具链不在 PATH，可通过 `STM32_TOOLCHAIN_BIN` 指定其 `bin` 目录。

需要 CMake 3.20+、Arm GNU Toolchain（本机验证版本为 14.3.Rel1）以及 Ninja。把工具链的 `bin` 加到当前终端的 `PATH`，在本目录执行：

```powershell
cmake -S . -B build -G Ninja -DCMAKE_TOOLCHAIN_FILE=cmake/arm-none-eabi.cmake -DCMAKE_BUILD_TYPE=MinSizeRel
cmake --build build
```

Windows 已安装 `mingw32-make` 时，也可在首次配置中把生成器换成 `-G "MinGW Makefiles"`。首次构建会联网获取固定版本的 STM32CubeF1 v1.8.7、CMSIS 设备支持和 HAL。构建生成 `build/mining_truck.elf`、`build/mining_truck.hex` 和 `build/mining_truck.map`。

Windows 上如果工具链打不开含中文的路径，可从英文目录访问源码。当前工作区已把 `D:\Code\STM32\local\experiment-firmware` 链接到本目录，工具链和产物也放在英文路径。复用本机构建目录时，在 PowerShell 执行：

```powershell
cmake --build D:/Code/STM32/local/build-firmware --parallel
```

## 烧录

将 ST-Link 接到战舰板的 SWD 接口，给主板供电。在 `1-STM32/` 执行：

```powershell
.\flash.ps1 -WhatIf
.\flash.ps1
```

也可以用 `.\flash.bat`。脚本让 OpenOCD 通过 ST-Link/SWD 烧录已构建的 `mining_truck.hex`，随后校验 Flash 并复位。使用台架 ACK 固件或自定义构建目录时，烧录传入与构建相同的 `-BenchCanAck` 或 `-BuildDir`。电脑接了多只 ST-Link 时，可用 `-ProbeSerial` 指定目标探针。OpenOCD 可从 PATH 获取，也可用 `STM32_OPENOCD` 指定 `openocd.exe`。

## CAN 和氛围灯

主循环每轮最多从 CAN1 收四帧，再推进氛围灯和串口心跳。灯效用 `HAL_GetTick()` 计时，串口心跳用中断发送，两者都不用 `HAL_Delay()`。

- **CAN1** 使用战舰 V4+ 的 8 MHz 外部晶振，`PA11` 为 RX，`PA12` 为 TX。启动时用静默内回环校验测试帧的 ID 和数据，然后切换到 **500 kbit/s 静默监听**。如果外部晶振启动失败，保留串口和灯效，串口会报告 CAN 已停用。
- **氛围灯** 由固件自动播放。五对灯按 `PC2/PF0`、`PF12/PF1`、`PF15/PF2`、`PF14/PF3`、`PF13/PF4` 正向点亮，全灭一拍后反向点亮，再全灭一拍。每拍 83 ms，GPIO 低电平点亮。

### 台架测试帧

断开电机动力供电，将战舰板的 P9 跳线切到 CAN 收发器侧。把 CANH、CANL 和参考地接到独立测试总线，总线两端各使用 120 Ω 终端。默认构建使用静默监听，由总线上另一个正常模式节点给发送端提供 ACK。台架只有适配器和 STM32 时，配置一个独立构建目录并加上 `-DMINING_TRUCK_BENCH_CAN_ACK=ON`，烧录后由 STM32 提供 ACK。复位时串口会显示 `can listen: 500 kbit/s bench ACK`。

发送 **扩展数据帧**，ID 填 `1ABCDE01`（十六进制），DLC 填 `1`。先单发 `00`，确认五对灯全灭，再单发 `01`，确认流水灯从第一对重新开始。重复发送当前状态的命令不会改变灯效进度。其他 ID、标准帧、远程帧、错误长度和未知数据只计入 `can_rx`。

`ambient_cmds` 统计格式正确的氛围灯命令。`last_ambient` 记录最近一次有效命令的 ID 和数据，例如 `1ABCDE01#00`。如果 `can_rx` 有变化而 `ambient_cmds` 没变化，核对帧格式、ID、DLC 和数据。

## 实板验证

战舰板 P4 跳线将 USART1 的 `PA9` 接到板载 CH340 的 RX。用串口终端以 **115200、8N1** 打开板载串口（本机为 COM7），复位后应看到：

```text
STM32F103ZET6 boot
can loopback: ok
can listen: 500 kbit/s silent
heartbeat can_rx=0 ambient_cmds=0 last_ambient=none
```

随后每秒输出自启动以来进入主循环的 CAN 帧数。启动自检帧在进入主循环前已读走。

通过 ST-Link V2 烧录并校验，在板上用静默内回环向主循环送入七帧。COM7 确认五条无关或格式错误的帧只增加收帧计数，两条有效命令分别被记录为 `1ABCDE01#00` 和 `1ABCDE01#01`。SWD 回读确认灯脚在关灯后持续全灭，开灯后恢复流水。用户已确认自动流水灯的实物效果。

外部 CAN 也已通过实板验证。Windows 用 `usbser.inf` 识别 CAN_LIN_Tool（本机 COM9）。用老师模拟器附带的 64 位 `ControlCAN.dll` 打开设备类型 `4`、通道 `0`，以 500 kbit/s 单发两条测试帧。台架测试期间通过 SWD 暂时将 CAN1 切到正常模式以提供 ACK。COM7 先报告 `can_rx=1 ambient_cmds=1 last_ambient=1ABCDE01#00`，再报告 `can_rx=2 ambient_cmds=2 last_ambient=1ABCDE01#01`。SWD 确认首次发帧后灯脚全灭，第二次发帧后恢复轮换。测试结束复位回静默监听，Flash 中的固件还是原来的监听版本。

- [`src/main.cpp`](src/main.cpp) 初始化时钟和串口，驱动主循环。
- [`src/can_bus.cpp`](src/can_bus.cpp) 用 HAL 配置 CAN1、自检并从接收 FIFO 取帧。
- [`src/ambient_light.cpp`](src/ambient_light.cpp) 管理五对氛围灯的 GPIO 与节奏。
- [`include/stm32f1xx_hal_conf.h`](include/stm32f1xx_hal_conf.h) 配置 HAL 所需的外设模块。
- [`cmake/stm32f103zet6.ld`](cmake/stm32f103zet6.ld) 定义 Flash、SRAM 和启动所需的段。
