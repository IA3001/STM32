# 矿卡 CAN 测试工具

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

单次 CLI 命令输出一行 JSON。每次运行创建一辆氛围灯开启、动力锁定、限速 100% 的虚拟矿卡；旧 `demo` 仍在同一辆车上依次关灯、开灯。网页服务在一个进程里保留虚拟状态：限速会限制生效油门，ALARM 会清零并锁定动力，切出 ALARM 后须重新解锁。虚拟设备的长按操作会在松手或续约中断后归零。真实固件的运动帧 TTL 单位为 100 ms，单次实际生效最多 500 ms。

## 真实设备

以下是供现场人员使用的接线和验收说明，不是 #9 的实板实测。按[固件验收步骤](../README.md#实物-can-测试)连接隔离 CAN 总线。历史 v0.1 氛围灯固件不驱动车轮；v0.2 已支持动力帧（见[跨端协议契约](../../docs/smartmine-contract.md#3-can-扩展帧协议)）。仅查看串口日志时，无需发送 CAN 帧。现场急停请使用物理断电。使用课程 CAN 模拟器配套的 `driver/x64/ControlCAN.dll`，各组在本机通过 `CAN_CONTROL_DLL` 指定路径。适配器参数为设备类型 `4`、通道 `0`、`500 kbit/s`。STM32 烧录普通固件后就能给 USB-CAN 应答，两节点直连也使用同一份固件。使用 `--verify-port` 前，先释放该串口。三条 CLI 都支持相同的实板选项。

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
| `firmware_confirmed` | 从本次发送前的基线起，`can_rx` 和对应命令计数各加 1，其他可见命令计数不变，最近执行帧与发送帧完全相同。`firmware` 是串口证据，不是实时遥测。 |
| `confirmation_failed` | DLL 已受理，但未能把固件回读归属到本次发送；**执行未知**，不是固件拒绝或没有执行。 |
| `error` | 可能未调用适配器（如回读暂停或缺少基线），也可能调用后没有获得受理结果。虚拟联锁拒绝也使用此状态。 |

对含帧的结果，`transmit_attempted:false` 表示未调用适配器发送；为 `true` 仅表示尝试发送。`adapter_accepted:true` 表示 DLL 明确受理，但不证明实际发上总线或送达。两者都不替代固件确认。若网页未收到命令结果，则不能据此判定未发送。

v0.2 使用带 `motor_cmds`、`actuator_cmds` 和 `last_frame` 的心跳。仅氛围灯可兼容 v0.1 的 `last_ambient`。带 `--verify-port` 时先取心跳基线。硬件模式下返回的业务字段只记录最近获确认的命令，不是当前车况；执行器帧可能改变动力，适配器受理后不再保留旧的动力字段。

### 回读暂停与恢复（由现场人员操作）

协议没有请求编号或启动代号，单凭心跳、等待、清空串口或重新打开进程不能排除上一帧迟到。只在隔离总线、同一工作目录的台架工具独占适配器和串口、没有其他发送方的条件下启用回读。首次启用或从旧版／其他工具切换时，也应先按下述步骤建立干净基线。

- 已尝试发送却没有可靠回执、发现计数断点或复位，或发送过程意外中断时，`.runtime/can-transmission.pending` 会保守地阻止后续硬件发送（含不带回读的命令）。CLI 和网页共用此标记；换命令、换端口或重启进程不会解除。虚拟模式不受影响。
- 不带串口的发送只报告适配器受理，可继续使用适配器模式，但会保留 `.runtime/can-adapter-only.pending`，在恢复之前不允许切换到带串口确认的发送。活动发送也会暂时占用标记，不能在发送进行时删除。
- 恢复前先停止所有台架发送进程。确认适配器的旧发送队列已由复位清除，复位 STM32，并在串口确认新的启动日志及 `can_rx=0`、命令计数全零、最近帧为 `none` 的心跳。释放读取日志的串口后，才手动移除本台架目录的上述标记（仅在存在时），再启动带 `--verify-port` 的台架；下一条命令会重新读取基线。不能完成这些步骤时保持暂停，不自动重试。

agent 可同时判断进程退出码和 JSON 的 `status`。本次执行成功返回 `0`，发送或确认失败返回 `1`，CLI 参数错误返回 `2`。

## 网页

网页使用 `3-Vue/dist/can.html`。首次在本机生成产物时，先准备[Vue 所需的 Node.js 和 npm](../../3-Vue/README.md#启动与停止)。

```powershell
.\START.ps1
.\STOP.ps1
```

新服务默认启动虚拟模式，并在启动前构建 Vue 产物。在浏览器打开脚本输出的 URL，默认入口为 `http://127.0.0.1:8765/can.html`。临时复用已有产物时可追加 `-SkipBuild`。使用 `-Port` 时，启动和停止传同一个值。运行日志在本目录的 `.runtime/`。

接入实物时用 `-Hardware -VerifyPort auto` 启动。启动脚本按 STM32 心跳自动识别串口，DLL 路径由 `-Dll` 或本机环境变量 `CAN_CONTROL_DLL` 提供。停止脚本按端口识别 CAN 模拟器进程。

### 从管理大屏启动真机

将同目录的 config.example.toml 复制为 config.local.toml。把 mode 改为 "hardware"，在 dll 填写 x64 ControlCAN.dll 的实际路径，例如 D:\drivers\x64\ControlCAN.dll。使用 TOML 单引号可直接填写 Windows 路径。也可留空使用启动管理大屏时的 CAN_CONTROL_DLL。verify_port = "auto" 会逐个扫描串口，只使用能输出合法 STM32 心跳的端口。留空时只报告适配器受理。

回到管理大屏的「CAN 模拟器」卡片。服务已停止时点「启动」，服务正在运行时点「重启」。这两个操作都会重新读取配置。点「打开」进入 CAN 测试工具，再选「真实设备」。设回 `mode = "virtual"` 并重启即可恢复纯虚拟模式。若启动失败，可查看大屏的 CAN 日志与本目录的 `.runtime/serve-8765.log`。回读暂停仍按[现场恢复步骤](#回读暂停与恢复由现场人员操作)处理。

也可在本目录构建 Vue 页面后，用 CLI 启动服务。

```powershell
npm.cmd --prefix ../../3-Vue ci
npm.cmd --prefix ../../3-Vue run build
uv run --locked python -E src/can_tool.py serve
```

若要切换虚拟设备和真实设备，给 `serve` 传入 `--mode hardware --verify-port COM7`，并在本机配置 DLL 和实际串口号。页面默认是虚拟设备。网页只请求同源的 `/api/can/*`；请从 Python 服务地址打开，不要跨源发送命令。

左侧控制氛围灯、蜂鸣器、动力和执行器。速度设定为正数时前进，为负数时后退。用「解锁并应用设置」单发速度和转向指令，用「停车并解锁」将输出归零并解锁动力，用「停车并锁定」单发锁定帧 `1ABCDE02#00000001`；选择动作、是否随执行器命令鸣响和限速后点击「下发动作与限速」。右侧显示各帧、状态及可用的串口计数和帧证据。日志可按命令、帧 ID、数据或错误搜索，也可按执行结果筛选。最新记录在前，每页 50 条；两种设备在当前页面各保留最近 2000 条，刷新重置日志。

### 单独启停蜂鸣器

点「开启蜂鸣器」提交一次手动鸣响请求，STM32 循环响 200 毫秒、停 300 毫秒。点「关闭蜂鸣器」清除手动请求。车辆处于 `ALARM` 与安全联锁时，关闭入口还会静音告警输出，但不会解除联锁，页面显示「告警已静音」。必须使用「彻底解除告警」发送 `ActuatorAction{mode:"IDLE",alarm:false}`，才能清除告警和安全联锁。虚拟设备显示模拟状态，真实设备显示上次 STM32 回读及报文的执行结果。

- 在本目录运行 `uv run --locked python -E src/can_tool.py buzzer on` 或 `uv run --locked python -E src/can_tool.py buzzer off`。真实设备按现有方式添加 `--mode hardware`、DLL 配置和自动检测所得的 `--verify-port`。
- 网页通过同源 `POST /api/can/buzzer` 提交 `{"mode":"virtual","enabled":true}`。关闭时传 `false`，真实设备使用 `hardware`。
- 发送 500 kbit/s CAN 扩展数据帧 `1ABCDE04#01` 或 `1ABCDE04#00`。启用串口确认后，发送前必须收到带 `buzzer_cmds` 的新固件心跳。发送后检查接收计数和蜂鸣器计数各加一、最近帧内容与预期一致、手动请求与有效鸣响状态一致。
- 命令结果和 `GET /api/can/status` 提供 `buzzer_enabled`（手动请求）、`buzzer_active`（有效鸣响）、`buzzer_alarm_active`（执行器鸣响请求）。三者是布尔值，尚未回读时为 `null`。`buzzer_active` 在循环间歇仍为真。回读失败时保留上次确认状态，报文记录显示失败原因。
- 现场分别听到实板响起和停止，记录对应两条报文的 STM32 回读。未配置 STM32 串口时，只能看到适配器受理。

### 按住前进和后退

先点「停车并解锁」，输入非零速度，再按住「按住前进」或「按住后退」。按钮决定方向，速度设定取绝对值，转向在按下时读取。松手、切到其它页面或失去焦点会请求停车。浏览器断开后，一旦本地服务超过 350 毫秒未收到续约，也会停止发送运动帧并尝试发出停车帧。每条长按运动帧的 TTL 为 300 毫秒，即使停车帧未送达，固件也会在最后一条运动帧的 TTL 到期时撤掉动力输出。

真实设备需要启用 STM32 串口回读，并烧录支持 `motion_only=1` 心跳的新固件。长按续发与松手停车都保留动力锁状态。锁定时，固件拒绝两种帧。现场在两轮架空、CAN 工具独占总线且暂停其它动力控制入口的条件下验收。先确认锁定时长按两轮保持静止，再解锁测试长按前进、后退和松手停车。最后点「停车并锁定」，确认再按方向按钮时两轮保持静止。长按过程中，STM32 周期心跳核对已发送的动力帧数量及最后一帧。停车需要固件回读确认左右轮输出为零。回读失败会终止长按，并按上文的现场恢复步骤处理。

## 验收记录

[#10 软件回归及待测清单](../../docs/t9-regression.txt) 记录本轮结果。自动化用的是虚拟状态或假适配器、假串口；真实总线 ACK 与串口业务回执仍需分开采证。

#9 的软件验收覆盖虚拟 CLI 和同源 HTTP 的三帧、非法参数、限速和 ALARM 联锁，以及假适配器和假串口的新旧心跳、计数、载荷与结果判定。另运行 STM32 宿主 CTest、Arm 台架构建和 Vue 测试及构建。未烧录、未连接真实串口或适配器、未发送真实 CAN、未调用 IoTDA；总线 ACK、电机、灯效和蜂鸣器留待现场确认。

以下为 v0.1 的历史记录，不是 #9 的实板凭证。Vue 构建和类型检查通过。CLI 实板验收时，COM7 分别回读 `1ABCDE01#00` 和 `1ABCDE01#01`，CLI 两次返回 `firmware_confirmed`。网页验收时另行烧录带 ACK 的台架构建，复位后检查到 CAN1 已进入正常模式。网页可在同一页切换两种设备。真实设备模式下点关灯和开灯，两条报文均显示「固件已确认」。切回虚拟设备后保留其独立的灯效状态和报文记录。

分栏改版后通过 Vue 构建和类型检查。浏览器中用 52 条虚拟报文验证搜索、结果筛选、模式切换时的日志隔离，以及两页分别显示 50 条和 2 条。滚动日志时表头保持可见，翻页后日志区回到顶部。
