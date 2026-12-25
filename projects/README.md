# 智慧矿卡自有工程
本目录放小组自己维护、可独立提交的工程源码。老师或参考资料里的工程（如 `local/newappcom`、`local/three`、`local/zhihuidianchang`）只用于查协议和借鉴实现，不再直接作为我们的交付工程修改。
| 目录 | 工程 | 定位 |
|---|---|---|
| `mine-hmi-android/` | 自有 Android 矿卡 HMI | 沿用老师 SDK `31`、Build Tools `30.0.1`、CameraX `1.1.0`、ONNX Runtime `1.14.0`；包名 `com.mine.hmi`，实现车灯 IoTDA 闭环与自训头盔模型识别 |
| `mine-digital-twin/` | 自有 Vue 数字孪生大屏 | Vue `3.5.48`、Vite `8.4.6`、Three.js `0.188.0`、TypeScript；含 Three.js 矿区场景、本地调度服务、局域网头盔事件接口与可选 IoTDA 桥接 |
## 联合调试最小路径
1. 在电脑上进入 `mine-digital-twin/`，执行 `npm install` 和 `npm run demo`。
2. 浏览器打开 `http://localhost:5173/`。顶栏会显示本机真实无线网卡对应的 `http://<电脑IP>:8787` 地址（虚拟网卡已排到后面）。
3. 构建并安装 `mine-hmi-android`，在 App 左侧“连接设置”中：
   - IoTDA 部分填写实体矿卡 `Device ID` 和手动 Token 或 IAM 账号信息。
   - 局域网调度地址填写上一步显示的 `http://<电脑IP>:8787`。
4. 平板识别到稳定的戴帽 / 疑似未戴帽结果后，通过 HTTP 局域网 POST 到大屏本地服务。大屏区分“实机 HMI”和“测试注入”。
5. 大屏的实体车灯光和传感器读取需要一个本地桥接服务（约定见 `mine-digital-twin/README.md`）。未配置桥接时大屏明确标为“仿真源”，不冒充实物数据。
## 当前未完成的现场工作
- Android APK 已通过构建和单元测试，但本次检查时 `adb devices` 没有设备，尚未安装到目标平板验证 CameraX、帧率与告警。
- 大屏 3D 场景、调度状态机和模拟局域网链路已通过自动测试与浏览器截图验证；尚未接入真实 STM32 实时位置（小车位置目前来自虚拟路网）。大屏默认加载 Blender 导出的矿卡和矿区资产。
- 平台提交、团队评审和跨三组共同验收仍需线下/平台确认。
