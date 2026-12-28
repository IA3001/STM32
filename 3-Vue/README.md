# 3-Vue · 矿区仿真与数字孪生大屏

虚拟模式、孪生 Mock、CAN 真机台架和实车验收的区别见[虚拟和现实链路说明](../docs/virtual-real-chain.md)。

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

## 本地开发管理大屏

项目提供一个统一的本地控制入口。它会启动 Vue 页面和本地编排服务，在一个页面中显示 STM32、CAN、SU-03T、Android、Vue 和孪生服务的接入状态。页面可以启停 Vue、孪生服务和 CAN 服务，也可以重启 CAN。孪生服务按 `twin-server/config.local.toml` 的 `mode` 启动，CAN 按 `can-simulator/config.local.toml` 选择虚拟或真机。接入实板见[从管理大屏启动真机](../1-STM32/can-simulator/README.md#从管理大屏启动真机)。页面可执行 STM32 宿主测试、普通构建、台架构建和烧录 `-WhatIf` 预检查。SU-03T 可以从页面执行 Release/Debug 本地构建和 UART 烧录 `-WhatIf` 预检查。Android 车机可以从页面构建 Debug APK，启动并安装已连接设备上的应用，停止车机应用，或监听 `adb logcat` 调试日志。构建产物会显示文件名、大小和 SHA-256，其余模块显示依赖状态和待接入提示。

在仓库根目录运行：

```powershell
.\tools\start_dashboard.ps1
```

大屏约定使用网页端口 `5678`，本地编排 API 使用 `5679`，因此不会占用 Vue 独立开发默认的 `5173`。浏览器打开 `http://127.0.0.1:5678/dashboard.html`。不自动打开浏览器时使用 `-NoBrowser`。结束本地服务：

```powershell
.\tools\stop_dashboard.ps1
```

卡片会显示当前操作的进度或失败原因。操作执行期间只禁用本模块的操作按钮，其他模块仍可使用，例如 Android 构建 APK 时可以同时启动孪生服务。

编排日志写入 `1-STM32/artifacts/dashboard/`。管理页面只绑定本机回环地址，不能替代真实设备的烧录确认和现场验收。

离线仿真只需启动 Vite。在线演示先在 `3-Vue/twin-server/` 执行 `uv run --locked twin-server --mode mock`，再在 `3-Vue/` 执行 `npm ci` 和 `npm run dev`，打开 `http://127.0.0.1:5173/`。需要台架时，另行启动 [`1-STM32/can-simulator`](../1-STM32/can-simulator/README.md#网页) 的 Python 服务，再打开台架脚本给出的地址。

## 北采区演练

在首页打开「北采区演练」或访问 `/north.html`。此页使用第三组 GLB 资产与路网，在浏览器内独立计时。点击两次「新增任务」，选择 4× 或 8×，装料后勾选通道清空再点「司机确认发车」。同时封闭主路和绕行可观察车辆在岔路口等待。打开绕行后，车辆到达卸料区并空车返场。重置只影响本页。

主矿区和北采区共用仿真辅车模型。主矿区保留驾驶舱、围栏和孪生服务，北采区的车号仅用于演练。详见[两组成果与验收](../docs/team-integration.md)。

## 本机配置

纯矿区仿真和车况样例开箱可用。需要改开发端口或显示 CAN 台架入口时，在 `3-Vue/` 复制模板。已有配置时直接编辑原文件。

```powershell
Copy-Item .env.example .env.local
```

| 配置项 | 填写内容 |
| --- | --- |
| `VUE_DEV_PORT` | Vite 独立开发端口，默认 `5173`。Windows 启停脚本依次读取 `-Port`、当前终端的 `VUE_DEV_PORT`、`.env.local`。统一管理大屏通过 `tools/start_dashboard.ps1` 固定使用 `5678`。 |
| `VITE_CAN_BENCH_URL` | 首页导航的 CAN 台架地址，例如 `http://127.0.0.1:8765/can.html`。留空隐藏入口。台架使用自己的[启动脚本](../1-STM32/can-simulator/README.md#网页)。 |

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

本机配置模板 [`twin-server/config.example.toml`](twin-server/config.example.toml) 随仓库提交；仅在需要 `live` 的现场环境中复制为同目录 `config.local.toml` 后填写，真实凭据只留本机。服务自身不做鉴权（见契约 13.1），只在可信局域网内开放 `--host`。`live` 模式缺少凭据时，依赖影子的接口返回 `401 UNAUTHORIZED`；上游 IoTDA 的 401/403 则分别映射为 `UNAUTHORIZED`/`FORBIDDEN`。上游错误（鉴权、权限、离线、超时、设备拒绝）统一按[契约错误包络](../docs/smartmine-contract.md#11-错误码表)返回。

Vite 开发和预览服务器把 `/api/v1`（含 `/api/v1/ws`）代理到 `http://127.0.0.1:8000`。单独托管 `dist/` 时，在线模式需要在同源网关配置相同的 HTTP 和 WebSocket 代理。`VITE_*` 只放可公开配置，不写 IoTDA 凭据。**当前已验证范围**：`mock` 模式全链路、`live` 模式下经注入的 fake IoTDA 客户端验证的影子查询、命令下发与各类上游错误映射；未使用真实华为云凭据或实车验证。

## 步行和驾驶

1. 全局视角支持拖动旋转、滚轮缩放和右键平移。点「接管作业员」切换到跟随视角。
2. 按 W A S D 或方向键步行。走到矿卡左侧的黄色圆环后，按 E 或点「上车」。
3. 驾驶时按 W 前进、S 倒车，行驶中按 A / D 转向。方向键也可以驾驶。松开油门会减速，按空格可更快停车。侧栏显示当前车速。
4. 点「驾驶舱镜头」或「前方道路镜头」查看随车变化的画面。切换镜头后，可继续驾驶。可以随时回到全局视角观察矿区。
5. 停车后按 E 或点「下车」。左侧出口被挡住时，先把车移到空地。按 Esc 或点「退出接管」回到全局并停止车辆。再次接管时从上次的位置继续。

鼠标点击场景可恢复键盘操作。切走窗口、页面或场景焦点后，按住的键会清除，车辆会停下。当前用平面上的简化运动、场景边界和近似碰撞验证操作流程。

## 目录与入口

| 入口 | 对应代码 | 用途 |
| --- | --- | --- |
| `/` | [`src/world/`](src/world/) | `WorldPage.vue` 管界面，`viewport.ts` 管键盘、渲染和镜头，`simulation.ts` 管步行、驾驶、上下车和碰撞。场景、矿卡与作业员模型分别在 `mine.ts`、`truck.ts` 和 `worker.ts`。 |
| `/telemetry.html` | [`src/telemetry/`](src/telemetry/) | 在线时每 1.5 秒轮询车队快照。断线时切回两条原有车况样例。 |
| `/can.html` | [`src/can/`](src/can/) | 独立台架页面。从 Python 台架服务地址打开，通过同源 `/api/can/` 查询状态、单发氛围灯/动力/执行器三帧并查看回执。孪生服务的 `/api/v1` 同源代理保持独立。 [台架网页](../1-STM32/can-simulator/README.md#网页) |

## 电子围栏、双车和调度

- 矿洞暗区 `DARK_ZONE` 启用自动前照灯策略。真实前照灯以车端 `LampMask` 为准，仍取决于车端的光敏读数。Mock 和离线场景会绘制本地暗区光束。坡道 `RAMP_ZONE` 把限速降到不高于 40%，驶离后恢复。装卸平台分为 `LOAD_ZONE` 和 `DUMP_ZONE`，进入后由服务端处理任务和停留时间。
- 给 `DEMO-01` 派发运石后，场景沿环路行经坡道与矿洞，再前往装卸位。巡检沿环路行驶。「接管作业员」会暂停自动巡航，退出接管前应停车下车。场景驾驶不会发送实车动力指令。连接时只为 `DEMO-01` 上报场景围栏进出，使用浏览器场景时间。请由单个大屏页面驱动同一辆车的围栏上报。
- `SIM-02` 用独立车道动画展示协同作业，遥测和任务阶段取自服务端。两车标牌及车队遥测显示来源和时间，优先使用 `reported_at`，缺失时使用 `observed_at`。离线大屏以本机样例时间标记，遥测页保留原始样例的采样时间。
- 调度侧栏使用 WebSocket 更新车队、任务和告警，连接时补拉历史任务与告警，忽略重复或落后的广播，检测到 `seq` 跳号会重拉 `/fleet`；重连后不会沿用旧连接的重拉结果。车端控制经同源代理，提供氛围灯、急停、装卸和安全解除。历史任务不能复位。安全解除先按最新围栏恢复或确认策略，再等设备确认清除联锁；失败保留任务联锁并显示错误。解除不会解锁动力，仍需核对车况。暗区策略只是启用自动前照灯，手动灯光开关对应 `AmbientStrip`。
- 告警原位标点固定在页面收到 WebSocket 告警时对应车辆的场景位置。接口没有告警地理坐标，页面重载后历史告警仍在时间轴，现场标点仅属于收到告警的会话。
- `world/simulation.ts`、`cruise.ts` 和 `geofence.ts` 使用纯数据，Three 场景负责绘制。`world/assets.ts` 提供 `TruckAssetLoader` 钩子，可在挂载前注册异步 Blender 模型加载器。模型使用 Y 向上、局部负 Z 为车头，每辆车返回独享模型。程序化车体可在加载时兜底，车灯、驾驶员和双路镜头保留在车体挂点上。

## 修改后怎么验收

[#10 回归记录](../docs/t9-regression.txt) 汇总本机 Mock 短链路、构建产物和未执行的现场项目。大屏上的 `SpeedPct` 是车端上报的生效油门百分比，不是场景的 km/h，也不是运动命令回执中的请求油门。

1. 在 `3-Vue/` 执行 `npm ci`、`npm run test` 和 `npm run build`。构建包含 `vue-tsc` 并生成 `index.html`、`telemetry.html`、`can.html`。可用 `npm run preview` 检查产物。
2. 以本机 Mock 连接首页。选择 `DEMO-01`，派发运石，观察坡道内的「服务端限速 40%」、矿洞暗区及装卸阶段。服务端默认已开启自动前照灯，进入暗区时可能没有新的 `EdgePolicy` 回执。要观察恢复策略，可先用 Mock 的控制代理把 `auto_headlight` 设为 `false`，保留 `auto_fan:true` 和 `speed_limit_pct:100`，再派车。
3. 在任务运行期间点击「模拟未戴安全帽（CRITICAL）」，核对告警时间轴、场景标点和 `SAFETY_HOLD` 停车。点击「安全解除」，确认现场风险解除后点击「确认解除联锁」。核对任务恢复到原阶段、`SafetyHold=false` 且动力仍锁定。模拟告警按钮仅在 Mock 中提供。Android 联调时由车机上报同一契约的事件。
4. 打开「实时车况」，确认两车来源和时间更新。live 广播读取带时间的影子缓存，不等待轮询；失败不会把缓存计入新的遥测历史样本。关闭孪生服务，检查离线样例切换和场景巡航。接管作业员，走近车门、上车驾驶、刹车下车，并检查四视角、双镜头和失焦停车。

- 台架有改动时从 Python 服务打开 `/can.html`，在虚拟设备依次验证氛围灯、解锁/运动、装卸/限速、ALARM 联锁及切出后重新解锁。核对日志的帧 ID、载荷和「虚拟执行」状态。实板验收需另核对串口及实物，不能把适配器受理当作执行。 [CAN 台架验收](../1-STM32/can-simulator/README.md#验收记录)
