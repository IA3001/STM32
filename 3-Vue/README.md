# 智慧矿卡｜北采区指挥中心

## 本地运行
1. 从源码首次运行或改完前端后，在项目根目录执行 `npm ci`（首次安装依赖）和 `npm run build`。构建使用 Node.js 20.19+（20.x）或 22.12+，先执行 TypeScript 类型检查，再由 Vite 生成 `dist/`。
2. 有 `dist/` 后，Windows 双击 `start.bat`，其他平台运行 `python3 start.py`。也可运行 `python backend/server.py` 后访问 http://127.0.0.1:8765/ 。运行需要 Python 3.10+ 和支持 WebGL 2 的浏览器。纯仿真模式无需云配置。关闭终端或按 Ctrl+C 停止服务。
3. 建议 1440 × 900 全屏。小屏可用 Ctrl + 减号缩小浏览器。若端口被占用，请先关闭上一次启动的服务。看不到模型时检查浏览器图形加速与 WebGL 2 支持。
4. 运行 python backend/test_center.py 复测八项用例，verification.txt 是本次输出。backend/core.py 保留原决策原型，实际运行入口为 backend/server.py。
5. 任务和日志驻留内存，刷新浏览器保留本轮进度，重置或重启服务会清空。暂停只停止仿真时间，仍可操作派单及路网。

局域网联调和日常开发都从 Python 的 8765 端口进入。修改前端时可另开终端运行 `npm run build:watch`，构建后刷新页面。给其他组分发时，把 `dist/` 随仓库一并提供，保留 `web/mine-map.json` 给 Python 调度读取。用构建好的版本运行时无需 Node.js。

## 接入本组实车

在仓库根目录用 PowerShell 安装 IoTDA SDK，并复制配置模板。

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
Copy-Item .env.example .env
```

填写本机 `.env`。启动进程中同名环境变量优先。

| 配置 | 填写值 |
| --- | --- |
| `IOTDA_APP_ENDPOINT` | IoTDA 实例的应用侧 HTTPS 地址 |
| `IOTDA_PROJECT_ID` | 实例所在区域的项目 ID |
| `IOTDA_INSTANCE_ID` | 实例路由要求时填写实例 ID |
| `IOTDA_DEVICE_ID` | 本组实车在 IoTDA 中的完整设备 ID，与 STM32、Android 一致 |
| `IOTDA_IAM_TOKEN` | 有设备影子查询和命令下发权限的同项目 IAM Token |

在 [IAM 获取用户 Token](https://support.huaweicloud.com/api-iam/iam_30_0001.html) 时，将 `auth.scope.project.id` 设为本组项目 ID，取响应头 `X-Subject-Token` 的值填入本机 `.env`。

运行 `.\.venv\Scripts\python.exe start.py`，访问 `http://127.0.0.1:8765/`，检查「实车车况」里的设备 ID 和上报时间。用「关闭车灯」发送 `SmartCockpit.Light`，核对新上报的 `lampSt=OFF` 和实体灯。灯控在大屏电脑本机操作，保持系统时间同步。换车或更新 Token 后重启 Python 服务。Vue 通过同源接口取数，Token 由 Python 读取。

运行 `.\.venv\Scripts\python.exe -m unittest discover -s backend` 检查调度与 IoTDA 请求格式。

## 课堂操作顺序
- 选择 2×，连点两次“新建运单”。查看候选到达时间、首车前往装载区、第二单排队。点车卡跟车，点“全景”恢复。
- 等待首车装载完成。选择“行人占道”和“疑似未戴帽”，改成“已戴帽”并点“司机确认”，观察拒绝提示。选“清空通道”后仍需再次确认。
- 发车前封闭主路及绕行路，再点“司机确认”。一号车驶至分岔口，二号车同时接单。只开放绕行路，观察一号车改道。已进入路段的车不会瞬移或中途折返。
- 等一号车驶入绕行路后恢复主路。二号车装完后清空通道并确认。观察主路选择、卸料翻斗、空车返场，核对已完成 02、等待 00、作业 00。
- 防护按钮是样例输入，未连接模型。通道状态也由操作员模拟。车辆编号沿用原方案，TRUCK-01 在本版未绑定实体设备。封路针对分岔入口，不是道路上即时制动。

## 可选平板接口
Android 车机在「连接设置」填写本组大屏地址 `http://大屏电脑局域网IP:8765` 和大屏车辆编号，默认 `TRUCK-01`。大屏派单并进入待检查后，可在平板安全检测页验证摄像头上报或带「测试输入」标记的样图。操作员在大屏点「清空通道」，司机在平板的「司机工作台」确认仿真发车。

仅在可信隔离演示网中用 python backend/server.py --lan 代替默认启动。平板访问电脑局域网 IP 的 8765 端口。服务不含鉴权和 TLS，禁止暴露到公网。GET /api/mine/state 获取 tasks 中 phase 为 WAIT_DRIVER 的条目。用当前 task_id、vehicle_id、check_id 替换下例对应值，通过 POST /api/mine/vision-events 提交 application/json。
```json
{"taskId":"H-001","vehicleId":"TRUCK-01","checkId":"替换为本轮编号","sampleSeq":1,"result":"WORN","source":"android_camera"}
```
sampleSeq 为递增非负整数。result 可取 WORN、SUSPECTED_NO_HELMET、UNKNOWN。source 仅为客户端声明。超期、重复和错车请求返回 HTTP 400。其他 POST 使用同样的 JSON 请求头，路径前缀均为 /api/mine/。
- tasks、reset 传空对象 {}。每次 tasks 新增一单。
- road 传 {"value":"MAIN"} 或 {"value":"BYPASS"} 切换入口。rate 的 value 取 0、1、2、4。
- lane 传 taskId、checkId、布尔值 value，true 表示清空。approve 传 taskId 和 checkId，确认发车。进度由后端推进。
- 摄像头取帧和推理由平板端负责。此处的调度车辆位置来自仿真。

## 模型与二次开发
web/models 下 mine 为矿区，truck 为单车。OBJ 与同名 MTL 应保持同目录，Blender 使用默认 OBJ 导入方向。可直接打开 .blend 编辑，再导出同名 GLB 到原处，重新构建前端并刷新页面。车厢节点前缀 Bed，车头朝 +X。build.py 是生成模型的 Blender 4.3 脚本，在本目录运行 blender -b -P build.py 将覆盖模型，修改前先备份。路点为 [X,Z]，在 Blender 中转换为 (X,-Z,高度)。改动路网后应重建矿区、重新构建前端并重启服务。

`web/App.vue` 是大屏页面，`web/dashboard.ts` 处理调度和实车接口，`web/scene.ts` 渲染矿区，`web/types.ts` 定义车况、灯控和调度数据类型。Vue 和 Three.js 依赖由 `package-lock.json` 锁定。设计目录附带画面与交互说明。
