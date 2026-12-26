# 矿卡 CAN 台架工具

在 `1-STM32/can-simulator/` 运行。先安装 `uv` 并将它加入 `PATH`。首次启动时，`uv` 会选用 Python 3.11 或更新版本，在本目录创建 `.venv`，并按 `uv.lock` 安装 `pyserial`。CLI 和 Vue 页面共用氛围灯命令，开灯对应扩展帧 `1ABCDE01#01`，关灯对应 `1ABCDE01#00`。

## 虚拟模式

```powershell
uv run --locked python -E src/can_tool.py ambient off
uv run --locked python -E src/can_tool.py ambient on
uv run --locked python -E src/can_tool.py demo
```

单次 CLI 命令输出一行 JSON。每次启动创建一辆初始开灯的虚拟矿卡，`demo` 在同一辆矿卡上依次执行关灯、开灯。网页服务在一个进程里保留虚拟灯的状态。

## 实物台架

按[固件验收步骤](../README.md#台架测试帧)连接 CAN 总线，保持电机动力供电断开。适配器使用老师模拟器附带的 64 位 `ControlCAN.dll`，设备类型 `4`、通道 `0`、`500 kbit/s`。默认固件使用静默监听。只有一个 USB-CAN 适配器时可用提供 ACK 的台架构建。若使用 `--verify-port`，先释放该串口再运行命令。

```powershell
$env:CAN_CONTROL_DLL = 'D:\path\to\ControlCAN.dll'
uv run --locked python -E src/can_tool.py ambient off --mode hardware --verify-port COM7
uv run --locked python -E src/can_tool.py ambient on --mode hardware --verify-port COM7
```

用本机的 DLL 路径和板载 CH340 端口替换示例值。也可以通过 `--dll` 传入 DLL 路径。`pyserial` 只用于 `--verify-port`。省略该选项时，工具返回适配器受理结果。

| `status` 字段 | 含义 |
| --- | --- |
| `simulated` | 虚拟矿卡已执行命令。 |
| `adapter_accepted` | DLL 已受理帧，灯效状态仍待固件确认。 |
| `firmware_confirmed` | STM32 发出了匹配的串口回执，`firmware` 包含接收计数、命令计数和对应帧。 |
| `confirmation_failed` | DLL 已受理帧，但串口确认失败。 |
| `error` | 发送前检查或适配器调用失败。 |

agent 可同时判断进程退出码和 JSON 的 `status`。本次执行成功返回 `0`，发送或确认失败返回 `1`，CLI 参数错误返回 `2`。

## 网页

```powershell
.\start.ps1
.\stop.ps1
```

也可以用同目录下的 `start.bat` 和 `stop.bat`。新服务默认启动虚拟模式，已有服务会直接给出其 URL。在浏览器打开脚本输出的 URL。缺少网页产物时会先构建，修改 Vue 后可用 `-Rebuild` 重新构建。用 `-Port` 指定其他端口时，启动和停止使用同一个值。运行日志在本目录的 `.runtime/`。

接入实物时用 `-Hardware -VerifyPort COM7` 启动，DLL 路径由 `-Dll` 或本机环境变量 `CAN_CONTROL_DLL` 提供。停止脚本按端口识别 CAN 模拟器进程。

也可在本目录构建 Vue 页面后，用 CLI 启动服务。

```powershell
npm --prefix ../../3-Vue ci
npm --prefix ../../3-Vue run build
uv run --locked python -E src/can_tool.py serve
```

打开 `http://localhost:8765/`。若要在网页上切换虚拟设备和真实设备，给 `serve` 传入 `--mode hardware --verify-port COM7`，并在本机配置 DLL。页面初始选择「虚拟设备」，点「真实设备」后再点击开灯或关灯，即可把命令发到战舰板。两个模式各自显示灯效状态和报文记录。

左侧切换设备和操作氛围灯，右侧查看报文记录。日志可按命令、帧 ID、数据或错误搜索，也可按执行结果筛选。最新记录排在前面，每页 50 条，滚动时表头固定。虚拟和真实设备在当前页面内各保留最近 2000 条记录，刷新页面后重新开始记录。

## 验收记录

Vue 构建和类型检查通过。CLI 实板验收时，COM7 分别回读 `1ABCDE01#00` 和 `1ABCDE01#01`，CLI 两次返回 `firmware_confirmed`。网页验收时另行烧录带 ACK 的台架构建，复位后检查到 CAN1 已进入正常模式。网页可在同一页切换两种设备。真实设备模式下点关灯和开灯，两条报文均显示「固件已确认」。切回虚拟设备后保留其独立的灯效状态和报文记录。

分栏改版后通过 Vue 构建和类型检查。浏览器中用 52 条虚拟报文验证搜索、结果筛选、模式切换时的日志隔离，以及两页分别显示 50 条和 2 条。滚动日志时表头保持可见，翻页后日志区回到顶部。
