# 3-Vue · 矿区仿真与数字孪生大屏

大屏组负责矿区仿真、车辆与事件的可视化，以及后续的实车监测和调度。这个目录使用 Vue 3、TypeScript、Vite 和 Three.js。当前离线版可步行、驾驶、切换镜头和查看两条车况样例。先跑通离线版，再接 CAN 台架或后续的业务服务。 [总项目与三端通信](../README.md) · [跨端协议契约](../docs/smartmine-contract.md)

## 启动与停止

进入 `3-Vue/`，使用 Node.js 22.18+ 的 22 系列或 Node.js 24.12+，并准备支持 WebGL 2 的浏览器。Windows 可以双击 `start.bat` 和 `stop.bat`，也可以在 PowerShell 运行：

```powershell
.\start.ps1
.\stop.ps1
```

启动后打开脚本输出的地址，默认是 `http://127.0.0.1:5173/`。本机缺少 Vite 时，脚本会执行 `npm ci`。切换分支后若已有 `node_modules` 但构建报告缺少依赖，先在 `3-Vue/` 运行 `npm.cmd ci` 按当前锁文件重装。临时指定端口时，启动和停止都传入同一个 `-Port`。日志在 `.runtime/`。

用终端直接运行 Vite 时执行下面两条命令，然后用 Ctrl+C 停止。

```sh
npm ci
npm run dev
```

首次打开首页，先试「接管作业员」和四种视角，再在「车况样例」切换读数。大屏纯仿真使用 Vite 即可。需要台架时，另行启动 [`1-STM32/can-simulator`](../1-STM32/can-simulator/README.md#网页) 的 Python 服务，再打开台架脚本给出的地址。

## 本机配置

纯矿区仿真和车况样例开箱可用。需要改开发端口或显示 CAN 台架入口时，在 `3-Vue/` 复制模板。已有配置时直接编辑原文件。

```powershell
Copy-Item .env.example .env.local
```

| 配置项 | 填写内容 |
| --- | --- |
| `VUE_DEV_PORT` | Vite 开发端口，默认 `5173`。Windows 启停脚本依次读取 `-Port`、当前终端的 `VUE_DEV_PORT`、`.env.local`。 |
| `VITE_CAN_BENCH_URL` | 首页导航的 CAN 台架地址，例如 `http://127.0.0.1:8765/can.html`。留空隐藏入口。台架使用自己的[启动脚本](../1-STM32/can-simulator/README.md#网页)。 |

Git 忽略 `.env.local`。改端口前先停止旧服务，或用 `stop.ps1 -Port <旧端口>` 停止，再按新配置启动。静态部署需重新构建才能更新导航链接。`VITE_*` 是浏览器可见的配置，只填写可公开的信息。实验大屏当前提供本地车况，IoTDA 凭据待服务端接入真实车况时配置。 [华为云控制台取值指南](../docs/iotda-console-guide.md) · [Vite 环境变量文档](https://vite.dev/guide/env-and-mode)

## 孪生与调度服务端

`twin-server/` 是基于 `uv` + FastAPI 的本地数字孪生与调度服务端，串联实车影子、AI 安全事件、电子围栏与 3D 调度大屏。接口（REST 与 WebSocket `/api/v1/ws`）以[跨端协议契约](../docs/smartmine-contract.md#6-孪生服务-rest-api)为准，默认端口 `8000`，默认只绑定 `127.0.0.1`。需要 `uv` 与 Python 3.11+。

| 操作 | 命令（在 `3-Vue/twin-server/` 运行） |
| --- | --- |
| 启动（默认 `mock`，零凭据） | `uv run twin-server` |
| 指定模式/地址/端口 | `uv run twin-server --mode live --host 0.0.0.0 --port 8000` |
| 使用另一份本机配置 | `uv run twin-server --config D:\path\to\config.local.toml` |
| 自动化测试 | `uv run pytest` |
| 健康检查 | `http://127.0.0.1:8000/api/v1/health` |

| 模式 | 行为 | 所需配置 |
| --- | --- | --- |
| `mock`（默认） | 内存闭环模拟两辆车（`DEMO-01` 由命令驱动、`SIM-02` 自动循环作业），调度、围栏、事件、命令回执全部本地生效。 | 无 |
| `live` | `DEMO-01` 经华为云官方 IoTDA Python SDK（`huaweicloudsdkiotda`）轮询设备影子（`ShowDeviceShadow`）并代理下发 `SmartCockpit` 命令（`CreateCommand`）；`SIM-02` 仍本地仿真。 | 本机 `config.local.toml` 的 `[iotda]` 项 |

本机配置模板在 [`twin-server/config.example.toml`](twin-server/config.example.toml)，复制为同目录 `config.local.toml` 后填写；模板与 `config.local.toml` 均不动仓库，真实凭据只留本机。服务自身不做鉴权（见契约 13.1），只在可信局域网内开放 `--host`；401、403 只来自 IoTDA 上游。`live` 模式缺少凭据时，依赖影子的接口返回 `401 UNAUTHORIZED` 结构化错误。上游错误（鉴权、权限、离线、超时、设备拒绝）统一按[契约错误包络](../docs/smartmine-contract.md#11-错误码表)返回。

大屏接入时，Vue 开发服务器把 `/api`（与 `/api/v1/ws`）代理到 `http://127.0.0.1:8000`，页面保持同源；代理配置由大屏实现维护。`VITE_*` 只放可公开配置，不写 IoTDA 凭据。**当前已验证范围**：`mock` 模式全链路、`live` 模式下经注入的 fake IoTDA 客户端验证的影子查询、命令下发与各类上游错误映射；未使用真实华为云凭据或实车验证。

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
| `/telemetry.html` | [`src/telemetry/`](src/telemetry/) | `samples.ts` 提供两条本地车况。切换时设备 ID 保持一致，采样时间、温度和湿度随样本变化。 |
| `/can.html` | [`src/can/`](src/can/) | 同一套 Vue 构建里的独立台架页面。实际联调时从 Python 服务地址打开，页面请求同源的 `GET /api/can/status` 和 `POST /api/can/ambient`。 [台架网页](../1-STM32/can-simulator/README.md#网页) |

## 模块与通信

```text
矿区仿真（已实现）  键盘 / 界面 → 浏览器内的仿真状态 → 人物、车辆、镜头和渲染
车况样例（已实现）  samples.ts → 车况页面
CAN 台架（已实现）  台架页 ↔ 本机 HTTP / JSON ↔ Python ↔ 虚拟设备或 USB-CAN
实车孪生（计划）    IoTDA 影子 / Android GPS 与检测事件 → 孪生服务 → Vue 车况与调度
双路演示（计划）    虚拟驾驶舱 / 道路画面 → Android 识别 → 识别事件关联同一虚拟车
```

矿区里的 `DEMO-01` 是场景车辆，操作改变浏览器内的位置、朝向和速度。CAN 页通过台架的设备模式选择目标。以后接实车车况时，由服务端读取本组 IoTDA 凭据和影子，浏览器读取服务端提供的业务数据。 [总项目各组独立配置](../README.md#各组独立配置)

## 大屏组接下来做什么

1. **开放矿区。** 从现有停车区和岔路扩展路线、作业区和任务。场景采用米制比例，Y 轴朝上，矿卡车头是车辆局部负 Z。先用手动驾驶验收路线，再逐项做驾驶辅助、虚拟车辆自动巡道及人工接管。更换 Blender 资产时核对尺寸、车头方向、原点和镜头安装点。
2. **双路演示。** Vue 已有朝向驾驶员的驾驶舱镜头和朝向前方的道路镜头，两路都随同一辆虚拟矿卡移动。下一步与 Android 对齐车号、画面来源、时间和识别事件格式，再验证画面传输与识别事件回传。 [车机组开发入口](../2-HMI/README.md)
3. **实车孪生与调度。** 从一辆实车和一组状态开始，把实车完整设备 ID、平板车号和调度车辆 ID 建立映射。把 IoTDA 影子、平板 GPS 和检测事件各自的来源与更新时间保留下来，供 Vue 监测和调度。需要灯控时复用 [`SmartCockpit.AmbientStrip` 命令及回执](../docs/ambient-strip.md)。

## 修改后怎么验收

- 在 `3-Vue/` 运行 `npm run build`，检查 TypeScript 与三个 HTML 入口。用 `npm run preview` 验证静态产物。
- 矿区内接管作业员、走近车门、上车驾驶、刹车下车。核对远处无法上车、行驶中无法下车、失焦停车、两路车载镜头随车移动及 Esc 回全局。
- 切换车况样例，确认同一设备 ID 下温度、湿度和采样时间都变化。
- 台架有改动时从 Python 服务入口跑一遍虚拟开关，用日志或 CLI 的 JSON 结果确认。实板验收再核对串口回执与灯效。 [CAN 台架验收](../1-STM32/can-simulator/README.md#验收记录)
