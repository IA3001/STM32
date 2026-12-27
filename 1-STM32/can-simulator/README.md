# 矿卡 CAN 台架工具

在 `1-STM32/can-simulator/` 运行。先安装 `uv` 并将它加入 `PATH`。首次启动时，`uv` 会选用 Python 3.11 或更新版本，在本目录创建 `.venv`，并按 `uv.lock` 安装 `pyserial`。CLI 和 Vue 页面共用[契约第 3 节的三条 500 kbit/s 扩展帧](../../docs/smartmine-contract.md#3-can-扩展帧协议)。

## 虚拟模式

```powershell
uv run --locked python -E src/can_tool.py ambient off
uv run --locked python -E src/can_tool.py ambient on
uv run --locked python -E src/can_tool.py motion armed -60 -50 3
uv run --locked python -E src/can_tool.py motion locked 0 0 1
uv run --locked python -E src/can_tool.py actuator LOAD off 40
uv run --locked python -E src/can_tool.py actuator ALARM on 40
uv run --locked python -E src/can_tool.py demo
uv run --locked pytest
```

单次 CLI 命令输出一行 JSON。每次运行创建一辆氛围灯开启、动力锁定、限速 100% 的虚拟矿卡；旧 `demo` 仍在同一辆车上依次关灯、开灯。网页服务在一个进程里保留虚拟状态：限速会限制生效油门，ALARM 会清零并锁定动力，切出 ALARM 后须重新解锁。虚拟模式不模拟看门狗；真实固件运动帧 TTL 单位为 100 ms，单次实际生效最多 500 ms。

## 实物台架

以下是供现场人员使用的接线和验收说明，不是 #9 的实板实测。按[固件验收步骤](../README.md#台架测试帧)连接隔离 CAN 总线。历史 v0.1 氛围灯固件不驱动车轮；v0.2 已支持动力帧（见[跨端协议契约](../../docs/smartmine-contract.md#3-can-扩展帧协议)），只做串口回读时不要给电机供电。不要把台架「急停 / 锁定」当作物理急停。使用课程 CAN 模拟器配套的 `driver/x64/ControlCAN.dll`，各组在本机通过 `CAN_CONTROL_DLL` 指定路径。台架参数为设备类型 `4`、通道 `0`、`500 kbit/s`。适配器和 STM32 是台架上的仅有两个节点时，使用 `-BenchCanAck` 构建并烧录固件。使用 `--verify-port` 前，先释放该串口。三条 CLI 都支持相同的实板选项。

```powershell
$env:CAN_CONTROL_DLL = 'D:\path\to\ControlCAN.dll'
uv run --locked python -E src/can_tool.py ambient off --mode hardware --verify-port COM7
uv run --locked python -E src/can_tool.py ambient on --mode hardware --verify-port COM7
```

示例中的 `COM7` 要换成本组战舰板的 CH340 端口。也可以通过 `--dll` 传入 DLL 路径。`pyserial` 用于 `--verify-port` 的串口回读。省略回读端口时，工具返回适配器受理结果。

| `status` 字段 | 含义 |
| --- | --- |
| `simulated` | 虚拟矿卡已执行命令。 |
| `adapter_accepted` | DLL 已受理帧，不代表总线 ACK 或固件执行。 |
| `firmware_confirmed` | 对应命令计数加 1，最近执行帧与发送帧完全相同。`firmware` 给出串口证据，不是实时执行器遥测。 |
| `confirmation_failed` | DLL 已受理帧，但未得到匹配的串口确认。可能是状态拒绝（如 `SafetyHold`）、总线或串口问题。 |
| `error` | 命令未执行，例如虚拟联锁拒绝、发送前缺少心跳或适配器调用失败。 |

v0.2 使用带 `motor_cmds`、`actuator_cmds` 和 `last_frame` 的心跳。仅氛围灯可兼容 v0.1 的 `last_ambient`。带 `--verify-port` 时先取心跳基线。硬件模式下返回的业务字段只记录最近获确认的命令，不是当前车况；执行器帧可能改变动力，适配器受理后不再保留旧的动力字段。现场发送和回读期间应由单一台架控制总线。

agent 可同时判断进程退出码和 JSON 的 `status`。本次执行成功返回 `0`，发送或确认失败返回 `1`，CLI 参数错误返回 `2`。

## 网页

网页使用 `3-Vue/dist/can.html`。首次在本机生成产物时，先准备[Vue 所需的 Node.js 和 npm](../../3-Vue/README.md#启动与停止)。

```powershell
.\start.ps1
.\stop.ps1
```

也可以用同目录下的 `start.bat` 和 `stop.bat`。新服务默认启动虚拟模式。在浏览器打开脚本输出的 URL，默认入口为 `http://127.0.0.1:8765/can.html`。缺少网页产物时会先构建，修改 Vue 后可用 `-Rebuild` 重新构建。使用 `-Port` 时，启动和停止传同一个值。运行日志在本目录的 `.runtime/`。

接入实物时用 `-Hardware -VerifyPort COM7` 启动，DLL 路径由 `-Dll` 或本机环境变量 `CAN_CONTROL_DLL` 提供。停止脚本按端口识别 CAN 模拟器进程。

也可在本目录构建 Vue 页面后，用 CLI 启动服务。

```powershell
npm.cmd --prefix ../../3-Vue ci
npm.cmd --prefix ../../3-Vue run build
uv run --locked python -E src/can_tool.py serve
```

若要切换虚拟设备和真实设备，给 `serve` 传入 `--mode hardware --verify-port COM7`，并在本机配置 DLL 和实际串口号。页面默认是虚拟设备。网页只请求同源的 `/api/can/*`；请从 Python 服务地址打开，不要跨源发送命令。

左侧控制氛围灯、动力和执行器。用「解锁 / 运动」单发动测，用「急停 / 锁定」单发固定帧 `1ABCDE02#00000001`；选择动作、蜂鸣器和限速后点击「下发动作与限速」。右侧显示各帧、状态及可用的串口计数和帧证据。日志可按命令、帧 ID、数据或错误搜索，也可按执行结果筛选。最新记录在前，每页 50 条；两种设备在当前页面各保留最近 2000 条，刷新重置日志。

## 验收记录

#9 的软件验收覆盖虚拟 CLI 和同源 HTTP 的三帧、非法参数、限速和 ALARM 联锁，以及假适配器和假串口的新旧心跳、计数、载荷与结果判定。另运行 STM32 宿主 CTest、Arm 台架构建和 Vue 测试及构建。未烧录、未连接真实串口或适配器、未发送真实 CAN、未调用 IoTDA；总线 ACK、电机、灯效和蜂鸣器留待现场确认。

以下为 v0.1 的历史记录，不是 #9 的实板凭证。Vue 构建和类型检查通过。CLI 实板验收时，COM7 分别回读 `1ABCDE01#00` 和 `1ABCDE01#01`，CLI 两次返回 `firmware_confirmed`。网页验收时另行烧录带 ACK 的台架构建，复位后检查到 CAN1 已进入正常模式。网页可在同一页切换两种设备。真实设备模式下点关灯和开灯，两条报文均显示「固件已确认」。切回虚拟设备后保留其独立的灯效状态和报文记录。

分栏改版后通过 Vue 构建和类型检查。浏览器中用 52 条虚拟报文验证搜索、结果筛选、模式切换时的日志隔离，以及两页分别显示 50 条和 2 条。滚动日志时表头保持可见，翻页后日志区回到顶部。
