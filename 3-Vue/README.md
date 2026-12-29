# 3-Vue · 矿区仿真与数字孪生大屏

虚拟模式、孪生 Mock、CAN 真实设备模式和实车验收的区别见[虚拟和现实链路说明](../docs/virtual-real-chain.md)。

大屏使用 Vue 3、TypeScript、Vite 和 Three.js，可在矿区场景中驾驶和巡航，连接孪生服务后可查看两车遥测、派车和处理 AI 告警。离线时保留场景操作和本地车况样例。 [总项目与三端通信](../README.md) · [跨端协议契约](../docs/smartmine-contract.md)

## 启动与停止

进入 `3-Vue/`，使用 Node.js 22.18+ 的 22 系列或 Node.js 24.12+，并准备支持 WebGL 2 的浏览器。Windows 可以双击 `start.bat` 和 `stop.bat`，也可以在 PowerShell 运行：

```powershell
.\start.ps1
.\stop.ps1
```

启动后打开脚本输出的地址，默认是 `http://127.0.0.1:5173/`。本机缺少 Vite 时，脚本会执行 `npm ci`。切换分支后若已有 `node_modules` 但构建报告缺少依赖，先在 `3-Vue/` 运行 `npm.cmd ci` 按当前锁文件重装。临时指定端口时，启动和停止都传入同一个 `-Port`。日志在 `.runtime/`。统一管理大屏已经占用 Vite 时，管理页会给第二个开发实例传入 `-BypassLock`，仍使用 `5173` 提供 Vue 页面。

用终端直接运行 Vite 时执行下面两条命令，然后用 Ctrl+C 停止。

```sh
npm ci
npm run dev
```

## 项目部署管理大屏

项目部署页面由 Vue 网页和一个一次性的 Node 本地进程桥接器组成。网页只负责模块卡片、按钮、状态和终端日志；Node 启动器只调用既有 PowerShell、uv、Gradle 等脚本并转发 stdout、stderr、退出码和进程状态，不实现设备或业务 API。

在仓库根目录执行唯一入口：

```powershell
.\tools\start_dashboard.ps1
# 只启动终端，不自动打开浏览器
.\tools\start_dashboard.ps1 -NoBrowser
```

入口会检查 Node.js 22+ 和 npm，按需安装依赖，构建 `3-Vue/dist`，再用系统动态分配的 `127.0.0.1` 端口打开页面。不需要 Python、PID 文件或手动维护 5678/5679。关闭启动器窗口或按 Ctrl+C 会清理由本次控制台启动的进程。

页面继续调用 STM32、CAN、SU-03T、Android、Vue 和孪生模块的既有脚本。启动器优先使用 PowerShell 7。打开模块时预热同一个 PowerShell，点击按钮立即显示受理进度。脚本的 stdout、stderr 和退出码通过持续的事件连接送到页面，连接断开后按日志序号补发。刷新会恢复上次选择的模块。日志窗口默认显示最新 500 行，搜索、复制和“更早日志”可访问本次启动器会话保留的完整输出。脚本失败时显示错误与退出码，按钮会恢复可用。模块自己的端口冲突只影响该脚本。

离线仿真只需启动 Vite。在线演示先在 `3-Vue/twin-server/` 执行 `uv run --locked twin-server --mode mock`，再在 `3-Vue/` 执行 `npm ci` 和 `npm run dev`，打开 `http://127.0.0.1:5173/`。需要测试 CAN 时，运行 [`1-STM32/can-simulator` 的启动脚本](../1-STM32/can-simulator/README.md#网页)，再打开脚本给出的地址。

## 北采区演练

在首页打开「北采区演练」或访问 `/north.html`。此页使用第三组 GLB 资产与路网，在浏览器内独立计时。点击两次「新增任务」，选择 4× 或 8×，装料后勾选通道清空再点「司机确认发车」。同时封闭主路和绕行可观察车辆在岔路口等待。打开绕行后，车辆到达卸料区并空车返场。重置只影响本页。

主矿区和北采区共用仿真辅车模型。主矿区保留驾驶舱、围栏和孪生服务，北采区的车号仅用于演练。详见[两组成果与验收](../docs/team-integration.md)。

## 本机配置

纯矿区仿真和车况样例开箱可用。需要改开发端口或显示 CAN 测试工具入口时，在 `3-Vue/` 复制模板。已有配置时直接编辑原文件。

```powershell
Copy-Item .env.example .env.local
```

| 配置项 | 填写内容 |
| --- | --- |
| `VUE_DEV_PORT` | Vite 独立开发端口，默认 `5173`。仅影响独立 `start.ps1`/`npm run dev`；项目部署管理入口使用动态回环端口。 |
| `VITE_CAN_BENCH_URL` | 首页导航的 CAN 测试工具地址，例如 `http://127.0.0.1:8765/can.html`。留空隐藏入口。CAN 测试工具使用自己的[启动脚本](../1-STM32/can-simulator/README.md#网页)。 |

Git 忽略 `.env.local`。改端口前先停止旧服务，或用 `stop.ps1 -Port <旧端口>` 停止，再按新配置启动。静态部署需重新构建才能更新导航链接。`VITE_*` 是浏览器可见的配置，只填写可公开的信息。IoTDA 凭据仅在孪生服务的本机配置中填写。 [华为云控制台取值指南](../docs/iotda-console-guide.md) · [Vite 环境变量文档](https://vite.dev/guide/env-and-mode)

## 孪生与调度服务端

`twin-server/` 是基于 `uv` + FastAPI 的本地数字孪生与调度服务端，串联实车影子、AI 安全事件、电子围栏与 3D 调度大屏。接口（REST 与 WebSocket `/api/v1/ws`）以[跨端协议契约](../docs/smartmine-contract.md#6-孪生服务-rest-api)为准，默认端口 `8000`，默认只绑定 `127.0.0.1`。需要 `uv` 与 Python 3.11+。

| 操作 | 命令（在 `3-Vue/twin-server/` 运行） |
| --- | --- |
| 启动（显式 `mock`，零凭据） | `uv run --locked twin-server --mode mock` |
| 指定模式/地址/端口（仅现场配置后） | `uv run --locked twin-server --mode live --host 127.0.0.1 --port 8000` |
| 使用另一份本机配置 | `uv run --locked twin-server --config D:\path\to\config.local.toml` |
| 自动化测试 | `uv run --locked pytest` |
| 健康检查 | `http://127.0.0.1:8000/api/v1/health` |

| 模式 | 行为 | 所需配置 |
| --- | --- | --- |
| `mock`（默认） | 内存闭环模拟两辆车（`DEMO-01` 由命令驱动、`SIM-02` 自动循环作业），调度、围栏、事件、命令回执全部本地生效。 | 无 |
| `live` | `DEMO-01` 经华为云官方 IoTDA Python SDK（`huaweicloudsdkiotda`）轮询设备影子（`ShowDeviceShadow`）并代理下发 `SmartCockpit` 命令（`CreateCommand`）；`SIM-02` 仍本地仿真。 | 本机 `config.local.toml` 的 `[iotda]` 项 |

本机配置模板 [`twin-server/config.example.toml`](twin-server/config.example.toml) 随仓库提交；仅在需要 `live` 的现场环境中复制为同目录 `config.local.toml` 后填写，真实凭据只留本机。普通接口依赖可信网络，实车驾控另行鉴权（见契约 13.1），只在可信局域网内开放 `--host`。`live` 模式缺少凭据时，依赖影子的接口返回 `401 UNAUTHORIZED`；上游 IoTDA 的 401/403 则分别映射为 `UNAUTHORIZED`/`FORBIDDEN`。上游错误（鉴权、权限、离线、超时、设备拒绝）统一按[契约错误包络](../docs/smartmine-contract.md#11-错误码表)返回。

指定车辆的[实车接管](../docs/issue-80-drive-handoff.md)需要启用专用固件、孪生鉴权和 HTTPS 网关。首次使用调度员或安全员的台架访问码登录，浏览器刷新后仍可查看状态。驾驶权只授予发起接管的窗口。当前人工台架交还后停车锁定。

Vite 开发和预览服务器把 `/api/v1`（含 `/api/v1/ws`）代理到 `http://127.0.0.1:8000`。单独托管 `dist/` 时，在线模式需要在同源网关配置相同的 HTTP 和 WebSocket 代理。`VITE_*` 只放可公开配置，不写 IoTDA 凭据。**当前已验证范围**：`mock` 模式全链路、`live` 模式下经注入的 fake IoTDA 客户端验证的影子查询、命令下发与各类上游错误映射；未使用真实华为云凭据或实车验证。

## 开放矿区

在「全景」中点车身或车号查看车况，点作业员查看步行状态，点围栏或标牌查看区域策略和服务端区内车辆。点空地收起信息卡。拖动旋转、滚轮缩放、右键平移。左上「场景对象」支持键盘选择和定位，右下可重置视角。车辆位置属于三维场景，实车数据以面板标注的来源及更新时间为准。

右栏切换 `DEMO-01` 和 `SIM-02`，在「车况」看遥测，「调度」派车和解除联锁，「驾控」接管或控制设备，「告警」回看事件。接管或交接期间保留驾控面板，点另一辆车只预览信息。实车交接启用时，受控车的运动和解锁操作使用台架入口，车端控制区保留紧急停车锁定、氛围灯和蜂鸣器。

离线时可巡航和接管仿真车。需要派车、服务端围栏及模拟视觉告警时，先启动孪生 Mock。

1. 给 `DEMO-01` 派发运石或巡检，确认场景自动驾驶。点击「接管车辆」，车辆保留任务，切换到人工驾驶和跟随视角。其他车辆继续按各自的驾驶来源运行。
2. 按 W / S 前进或倒车，A / D 转向，空格刹车。也可用方向键。全局、跟随、驾驶舱和前方道路镜头均可查看目标车。停车后可按 E 下车步行，从车门旁按 E 上车。
3. 点「交还车辆」或按 Esc，核对车辆驻车。点「恢复自动驾驶」，仿真司机回到环路并继续当前任务。页面清楚显示驾驶来源、车辆、数据源和剩余接管时间。
4. 分别验证场景焦点丢失、浏览器切走、Mock 断链、30 秒接管到期和模拟重度告警。每个事件都清除输入、停车并结束接管。重新连接或解除联锁后，操作员可再次接管或显式恢复自动驾驶。
5. 孪生和大屏一起更新。浏览器模拟围栏与告警附带 Mock 模式约束。IoTDA live 连接时，开放矿区保留车队、调度和明确发起的车端操作，上位机仿真驾驶与浏览器场景围栏不上行。实车控制权移交由 #80 跟踪。

## 目录与入口

| 入口 | 对应代码 | 用途 |
| --- | --- | --- |
| `/` | [`src/world/`](src/world/) | `WorldPage.vue` 管界面，`viewport.ts` 管键盘、渲染和镜头，`simulation.ts` 管步行、驾驶、上下车和碰撞。场景、矿卡与作业员模型分别在 `mine.ts`、`truck.ts` 和 `worker.ts`。 |
| `/telemetry.html` | [`src/telemetry/`](src/telemetry/) | 在线时每 1.5 秒轮询车队快照。断线时切回两条原有车况样例。 |
| `/can.html` | [`src/can/`](src/can/) | 独立 CAN 测试页面，从 CAN 模拟器脚本输出的地址打开，通过同源 `/api/can/` 查询状态、发送氛围灯、动力、执行器和蜂鸣器控制帧并查看回执。孪生服务的 `/api/v1` 同源代理保持独立。 [CAN 测试网页](../1-STM32/can-simulator/README.md#网页) |

## 电子围栏、双车和调度

蜂鸣器在「车端控制」里点按「开启蜂鸣器」「关闭蜂鸣器」。`mock` 和 `SIM-02` 显示模拟状态，`live` 的 `DEMO-01` 经 IoTDA 请求 STM32。实板验收先部署[蜂鸣器物模型](../docs/smartmine-contract.md#211-buzzercontrol)和固件，再在板旁核对鸣响、静音及车端回读。

- 矿洞暗区 `DARK_ZONE` 启用自动前照灯策略。真实前照灯以车端 `LampMask` 为准，仍取决于车端的光敏读数。Mock 和离线场景会绘制本地暗区光束。坡道 `RAMP_ZONE` 把限速降到不高于 40%，驶离后恢复。装卸平台分为 `LOAD_ZONE` 和 `DUMP_ZONE`，进入后由服务端处理任务和停留时间。
- 给 `DEMO-01` 派发运石后，场景沿环路行经坡道与矿洞，再前往装卸位。巡检沿环路行驶。Mock 连接下，仅 `DEMO-01` 的浏览器场景位置驱动服务端围栏进出，使用浏览器场景时间。请由单个大屏页面驱动同一辆车的围栏上报。
- `SIM-02` 用独立车道动画展示协同作业。接管时暂停本车自动场景行驶。遥测和任务阶段继续取自服务端。点选任一车辆后，车况面板显示来源和时间，优先使用 `reported_at`，缺失时使用 `observed_at`。离线大屏以本机样例时间标记，遥测页保留原始样例的采样时间。
- 调度侧栏使用 WebSocket 更新车队、任务和告警，连接时补拉历史任务与告警，忽略重复或落后的广播，检测到 `seq` 跳号会重拉 `/fleet`；重连后不会沿用旧连接的重拉结果。车端控制经同源代理，提供氛围灯、急停、装卸和安全解除。历史任务不能复位。安全解除先按最新围栏恢复或确认策略，再等设备确认清除联锁；失败保留任务联锁并显示错误。解除不会解锁动力，仍需核对车况。暗区策略只是启用自动前照灯，手动灯光开关对应 `AmbientStrip`。
- 告警原位标点固定在页面收到 WebSocket 告警时对应车辆的场景位置。接口没有告警地理坐标，页面重载后历史告警仍在时间轴，现场标点仅属于收到告警的会话。
- `world/simulation.ts`、`cruise.ts` 和 `geofence.ts` 使用纯数据，Three 场景负责绘制。`world/assets.ts` 提供 `TruckAssetLoader` 钩子，可在挂载前注册异步 Blender 模型加载器。模型使用 Y 向上、局部负 Z 为车头，每辆车返回独享模型。程序化车体可在加载时兜底，车灯、驾驶员和双路镜头保留在车体挂点上。

## 修改后怎么验收

[#10 回归记录](../docs/t9-regression.txt) 汇总本机 Mock 短链路、构建产物和未执行的现场项目。大屏上的 `SpeedPct` 是车端上报的生效油门百分比，不是场景的 km/h，也不是运动命令回执中的请求油门。

1. 在 `3-Vue/` 执行 `npm ci`、`npm run test` 和 `npm run build`。构建包含 `vue-tsc` 并生成 `index.html`、`telemetry.html`、`can.html`。可用 `npm run preview` 检查产物。
2. 以本机 Mock 连接首页。选择 `DEMO-01`，派发运石，观察坡道内的「服务端限速 40%」、矿洞暗区及装卸阶段。服务端默认已开启自动前照灯，进入暗区时可能没有新的 `EdgePolicy` 回执。要观察恢复策略，可先用 Mock 的控制代理把 `auto_headlight` 设为 `false`，保留 `auto_fan:true` 和 `speed_limit_pct:100`，再派车。
3. 在任务运行期间点击「模拟未戴安全帽（CRITICAL）」，核对告警时间轴、场景标点和 `SAFETY_HOLD` 停车。点击「安全解除」，确认现场风险解除后点击「确认解除联锁」。核对任务恢复到原阶段、`SafetyHold=false` 且动力仍锁定，再显式恢复场景自动驾驶。模拟告警按钮仅在 Mock 中提供。Android 联调时由车机上报同一契约的事件。
4. 打开「实时车况」，确认两车来源和时间更新。live 广播读取带时间的影子缓存，不等待轮询；失败不会把缓存计入新的遥测历史样本。关闭孪生服务，检查离线样例切换与断链停车，再显式恢复场景驾驶。验证四视角、双镜头、接管、交还和失焦停车。

- 修改 CAN 工具后，启动工具并打开 `/can.html`，在虚拟设备依次验证氛围灯、解锁/运动、装卸/限速、ALARM 联锁及切出后重新解锁。核对日志的帧 ID、载荷和「虚拟执行」状态。实板验收需另核对串口及实物，不能把适配器受理当作执行。 [CAN 验收](../1-STM32/can-simulator/README.md#验收记录)
