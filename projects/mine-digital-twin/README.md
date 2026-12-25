# 智慧矿卡数字孪生大屏（自有 Vue 工程）
从零新建的 Vue 3 + TypeScript + Three.js 数字孪生工程，不基于 `local/three`（Vue CLI 旧城市项目）或 `local/zhihuidianchang`（Vue 2 智慧电厂模板）修改。
## 技术栈
| 依赖 | 当前版本 |
|---|---|
| Vue | `3.5.48` |
| Vite | `8.4.6` |
| Three.js | `0.188.0` |
| TypeScript | `6.0.3` |
| 测试 | Vitest `5.x`、Playwright Core（调用本机 Chrome） |
运行环境建议 Node `24`（本机 `v24.18.0`），Vite 8 需要现代 Node 版本。
## 启动方式
### 开发联调（同时启动调度 API 和前端）
```powershell
cd D:\Code\STM32\projects\mine-digital-twin
npm install
npm run demo
```
- 前端页面：`http://localhost:5173/`（监听 `0.0.0.0:5173`）。
- 本地调度 API：`http://localhost:8787/api/mine/state`。
- API 启动日志和网页顶栏/设置弹窗会列出 Android 可填写的局域网地址，并优先列出真实 WLAN 网卡（本机当前为 `http://172.18.224.117:8787`，IP 变化以启动日志为准）。
### 只启动前端
执行 `npm run dev`。如果 `8787` 的调度 API 没开，页面会自动退回**浏览器本地仿真**，派车、占道、封路绕行仍可操作，顶栏显示“浏览器本地仿真”。Android 跨设备上报头盔事件时必须启动本地 API。
### 单端口运行构建产物
```powershell
npm run build
npm run server
```
打开 `http://localhost:8787/`。本地服务会直接托管 `dist/` 静态文件并提供 API，适合演示电脑固定运行。
## 已实现内容
- **全屏矿区**：默认加载 Blender 建模的分层采坑、矿堆、装卸设备、灯杆和安全检查区。实时道路状态、封路栏杆、落石和占道行人由 Three.js 按业务状态展示。
- **车辆表现**：两台调度车辆默认使用 Blender 矿卡模型，包含轮胎滚动、运输载货、卸料翻斗与尾门、警示灯闪烁和前照灯开关。位置与航向按渲染帧插值。
- **视角控制**：总览、装载区、岔路口、跟车四种镜头预设，支持 OrbitControls 旋转/缩放。
- **调度状态机**：Dijkstra 最短路径（主路岔口至卸料 14 秒、绕行 22 秒）、多车预计到达时间选车、装载位/卸料位占用、司机确认发车、车道占用禁发车、主路封闭绕行、全部封路原地等待与通路恢复。
- **数据分源展示**：位置与派车明确标注来自仿真路网；车灯/温湿度默认标为“仿真源”。配置了 IoTDA 本地桥接后，车灯与环境数据才切换为 `iotda` 来源，且车灯只随桥接回报更新。
- **HMI 头盔联动**：接收 Android 局域网 POST。`camera_live` 显示“实机 HMI”，`test_fixture` 明确显示“测试注入”。疑似无帽触发安全员复核提示，但不直接替代“车道占用”锁车；车道通行由独立车道状态与司机确认决定。
- **建模文件**：[可编辑 Blender 工程](assets/blender/mine-haulage.blend)、[矿区 OBJ](assets/blender/mine-haulage.obj) 与 [配套 MTL](assets/blender/mine-haulage.mtl)。设置弹窗可填写自定义矿卡 GLB URL，节点约定见 [模型说明](public/models/README.md)。
## 本地 HTTP 接口
| 方法 | 路径 | 请求体 / 说明 |
|---|---|---|
| GET | `/api/health` | 健康检查 |
| GET | `/api/mine/state` | 完整车辆、任务、封路、头盔、日志状态 |
| GET / POST | `/api/mine/config` | 查看或保存内存中的 `bridgeUrl`；GET 还返回 Android 局域网地址列表 |
| POST | `/api/mine/tasks` | 创建运石任务并自动选车 |
| POST | `/api/mine/driver-confirm` | `{"vehicleId":"TRUCK-01"}`；占道返回 HTTP 409 |
| POST | `/api/mine/lane` | `{"occupied":true,"kind":"pedestrian"}` |
| POST | `/api/mine/roads/toggle` | `{"roadIds":["fork-main","main-unload"],"closed":true}` |
| POST | `/api/mine/helmet-events` | 接收 Android 上报（见下） |
| POST | `/api/mine/speed` | `{"value":1}`，支持 1 / 2 / 4 倍速 |
| POST | `/api/mine/advance` | `{"seconds":16}`，快速推进仿真时间（演示脚本用） |
| POST | `/api/mine/reset` | 重置场景到初始待命状态 |
| POST | `/api/mine/lamp` | `{"vehicleId":"TRUCK-01","on":true}`；有桥接时转发命令，无桥接时切仿真灯 |
Android 上报格式：
```json
{"deviceId":"PAD-01","verdict":"SUSPECTED_NO_HELMET","helmetCount":0,"headCount":1,"confidence":0.88,"source":"camera_live"}
```
## IoTDA 本地桥接约定（待与板端联调）
浏览器不直接持有华为云 IAM 账号密码。大屏服务可连接一个运行在电脑上的本地桥接地址（设置弹窗填写，或启动时设环境变量 `IOTDA_BRIDGE_URL`）：
- `GET {bridgeUrl}/shadow` → 返回 JSON 属性，例如 `{"lampSt":"OFF","Temp":"26.4","Humi":"43","Lumi":"680","carSpd":"0","btrNum":"86"}`。
- `POST {bridgeUrl}/command` → 接收 `{"serviceId":"SmartCockpit","commandName":"Light","paras":{"Light":"ON"}}`。
桥接收到命令后应调用 IoTDA `/commands` 下发，并持续从设备影子获取最新 `lampSt`。**这个桥接小程序本身尚未包含在本前端仓库内**，是下一步接真实小车时需要优先补的模块。
## 目录结构
```text
src/
├── scene/MineScene.ts              # Three.js 场景、车模、道路、装卸设施、镜头与 GLB 加载
├── components/MineScene.vue        # Vue 与 Three 生命周期桥接
├── composables/useMineController.ts# 服务端轮询、本地回退仿真、交互动作
├── domain/{engine.js, engine.d.ts, engine.test.js} # 前后端共用调度状态机与单元测试
├── App.vue                         # 中文调度工作台
└── style.css
server/index.mjs                    # Node 原生 HTTP 服务 + 静态托管 + 可选桥接转发
public/mine-map.json                # 路网节点、路段、用时和三维点坐标（前后端共用）
scripts/verify-scene.mjs            # Playwright 桌面/移动端、画布像素、联动与重叠检查
```
## 验证命令
```powershell
npm test          # 6 组调度规则单元测试
npm run build     # vue-tsc 类型检查 + Vite 生产构建
# 先保持 npm run demo（或 npm run server + npm run dev）正在运行，再执行：
npm run qa        # 桌面 1440×900、移动端 390×844 截图与画布非空/联动检查
```
浏览器验收报告与截图输出在 `artifacts/qa/`（已 gitignore）。当前验证结果：单元测试与生产构建通过，桌面/移动画布非空、无横向溢出、占道禁发车、模拟实机头盔事件上报与主路绕行联动全部通过，无浏览器控制台错误。Vite 会对 Three.js 主包给出 >500KB 的常规体积提示，不影响运行。
