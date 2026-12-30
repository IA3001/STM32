# 智慧矿卡数字孪生交接清单

## 先看哪一页

| 目标 | 默认地址 | 数据来源 |
| --- | --- | --- |
| 联调车辆与控制面板 | [矿卡孪生](http://127.0.0.1:5189/fleet.html) | 本机 Mock 服务的 DEMO-01、SIM-02 |
| 演示开门、举斗和多车跟拍 | [独立演示](http://127.0.0.1:5189/fleet.html?demo=1) | 浏览器中的三台演示车 |
| 查看原有调度与电子围栏 | [开放矿区](http://127.0.0.1:5189/) | 本机 Mock 服务与场景仿真 |

## Windows 快速启动

1. 准备 Node.js 24.12+、Python 3.11+ 和 uv。首次启动需联网下载依赖。解压交付包或检出分支后进入 `3-Vue`。
2. 双击 `demo.bat`。脚本安装缺少的前端依赖，使用 uv 同步后端锁文件，构建后在本机回环地址启动网页、REST 和 WebSocket。未安装 uv 时可复用已装好依赖的 `twin-server/.venv`。
3. 页面右上角应显示“孪生 · Mock”。按 Ctrl+C 退出演示。重新启动会重置模拟车辆。端口占用时，可在此目录执行 `.\demo.bat --port 0`，以启动窗口显示的地址为准。服务器环境可加 `--no-browser`。
4. 单独执行 `.\demo.bat --test` 会完成类型检查、生产构建、前端测试和后端测试，不会打开浏览器。若切换分支后依赖版本不同，先执行 `npm.cmd ci`。

Linux 或 macOS 可在 `3-Vue` 运行以下命令。

```sh
npm ci
npm run build
cd twin-server
uv run --locked python -m twin_server.demo --no-browser
```

## 两分钟验收

| 操作 | 应看到的结果 |
| --- | --- |
| 打开 `/api/v1/health` | mode 为 mock，iotda_configured 为 false |
| 选择 DEMO-01，切换灯带两次 | 侧面灯带颜色和面板状态同步，最后恢复初始状态 |
| 停车时选择装料、卸料，等待举升，再结束装卸 | 执行状态变化，货斗举升后落下 |
| 解锁动力，点动前进，等待归零，再锁定动力 | 油门短时显示 35%，随后回到 0% |
| 切换到 SIM-02，再点矿区调度 | 车号与面板一致，可在全景和跟车间切换 |
| 选择独立演示，开启驾驶室门后尝试加速 | 页面提示先关门，独立演示不下发云端命令 |

## 云端组交接

一键演示固定使用 Mock。需要真实影子时，使用 [README 中的 Live 流程](README.md#矿卡孪生)，单独启动孪生服务与 Vue 开发服务器。默认端口分别为 8000 和 5173。已有可信孪生服务时，只需配置 `TWIN_SERVER_URL` 并重启 Vite。静态部署需将同源 `/api/v1` 和 WebSocket 转发至服务端。

- 云端组负责 IoTDA 实例、产品与设备注册，板端联网和 SmartCockpit 属性上报。提供可信服务地址，或由授权人员在服务端填写 `config.local.toml`。从 `twin-server/config.example.toml` 复制模板。凭据不进入浏览器、仓库或截图。
- 数字孪生组核对 `DEMO-01` 的 `telemetry_source.kind` 为 `iotda_shadow`，记录至少两次递增的 `reported_at` 和对应的温湿度、灯位变化。SIM-02 是模拟车。命令接收回执和设备实际执行分开验收。
- 3.5 秒没有新车队数据或影子超过 15 秒时，孪生页暂停动作。油门百分比不换算实际车速。装卸、轮转仅作示意。当前位置、载荷和举升角不能作为实测值。
- 实车操作保留原项目的权限和联锁流程。验收时按组内设备授权操作，记录实物和回读结果。

## 代码入口

模型与场景位于 `src/fleet`。其中 `blender.mjs` 加载 [Blender 矿车](models/README.md) 并绑定部件，`truck.mjs` 提供共用动画与备用车体，`mine.mjs` 定义矿区，`rig.ts` 连接开放矿区，`bridge.ts` 和 `telemetry.ts` 处理孪生数据，`TwinPanel.vue` 展示遥测与控制。独立启动入口位于 `twin-server/src/twin_server/demo.py`。
