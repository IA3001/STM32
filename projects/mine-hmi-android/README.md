# 智慧矿卡 HMI（自有 Android 工程）
这是新建的独立 Android 应用，不基于 `local/newappcom` 工程修改，也不与其共用包名。应用名“智慧矿卡 HMI”，包名 `com.mine.hmi`，可与老师参考 App（`com.chongqing.carinfo`）并排安装。
## 与老师的 SDK / 构建环境保持一致
| 项目 | 值 |
|---|---|
| SDK 路径 | `D:\develop\Android\SDK`（写在本地 `local.properties`，该文件不进 Git） |
| compileSdk / buildToolsVersion | `31` / `30.0.1` |
| minSdk / targetSdk | `30` / `32` |
| Gradle / AGP | `6.1.1` / `4.0.1` |
| JDK / Java 源码兼容 | JDK 8（本机 `C:\Users\N\.jabba\jdk\system@1.8`） / `VERSION_1_8` |
| NDK / ABI | `21.0.6113669` / `arm64-v8a` |
| CameraX / ONNX Runtime | `1.1.0` / `1.14.0` |
注意：Gradle 6.1.1 不能用系统默认的 Java 17 启动，构建前请把 `JAVA_HOME` 指到 JDK 8。
## 构建与安装
```powershell
cd D:\Code\STM32\projects\mine-hmi-android
$env:JAVA_HOME = 'C:\Users\N\.jabba\jdk\system@1.8'
.\gradlew.bat assembleDebug testDebugUnitTest
adb install -r app\build\outputs\apk\debug\app-debug.apk
```
APK 内已包含自训模型 `app/src/main/assets/helmet3_trained.onnx`（输入 `[1,3,320,320]`，输出 `[1,7,2100]`，类别顺序 `helmet / head / person`），并通过 `aaptOptions.noCompress 'onnx'` 保证模型文件不压缩。
已验证：`assembleDebug` 和 `testDebugUnitTest` 通过，APK 包名为 `com.mine.hmi`、`compileSdkVersion='31'`、`sdkVersion='30'`、`targetSdkVersion='32'`，模型文件在 APK 内未压缩。当前未连 Android 设备，实机安装与摄像头测试待做。
## 页面与模块
- **安全检测**（启动默认页）：
  - CameraX 取流，使用 `PreviewView.ImplementationMode.COMPATIBLE` 纹理渲染，减少截图/投屏黑屏风险。
  - 模型后台异步加载；模型状态、摄像头预览状态、识别开关分别更新，开关真正绑定/解绑 ImageAnalysis，不会出现“待接入但仍在检测”的假状态。
  - `OverlayView` 画头部检查区与检测框，用 `FIT_CENTER` 坐标映射还原框位置。
  - `HelmetDecisionEngine` 只看检查区内 `helmet` / `head` 数量与冲突关系，连续 3 次一致才改变稳定结论：`helmet×1 且无 head` → `WORN`；`head×1 且无 helmet` → `SUSPECTED_NO_HELMET`；多人/重叠冲突 → `UNKNOWN`；空区 → `NO_TARGET`。
  - 阈值默认 `0.45`（滑杆范围 `0.25~0.65`）。已知自训模型的 `person` 类召回率接近 0，本工程不依赖 `person` 框单独判无帽。
  - 测试按钮发送带 `source="test_fixture"` 的事件，大屏会明确标为测试注入。
- **运行总览**：展示影子属性 `lampSt`、`Temp`、`Humi`、`Lumi`、`carSpd`、`btrNum`、`doorSt`、`egnSt`、`wheelSt` 与最近同步时间。
- **车灯控制**：向 `SmartCockpit` 服务的 `Light` 命令发送 `{"Light":"ON"}` 或 `{"Light":"OFF"}`。按钮先显示“等待板端回报”，只有轮询到云端 `lampSt` 与目标一致才确认闭环成功；9 秒未一致则显示回报超时，不做假亮假灭。
- **连接设置**：保存在平板本地 `SharedPreferences`。源码未写死老师示例中的账号或密码。支持手动粘贴 `X-Auth-Token`（优先），或填写 IAM Domain、用户名、密码和 Region，由 App 调 IAM `POST /v3/auth/tokens` 获取并缓存 Token（不写日志）。
## 代码结构
```text
app/src/main/java/com/mine/hmi/
├── MainActivity.java                  # 导航、设置、IoTDA 轮询、车灯闭环、事件上报
├── ai/
│   ├── HelmetSafetyController.java    # CameraX 绑定、后台 ONNX 推理、FPS 统计
│   ├── HelmetDetector.java            # letterbox 预处理、YOLOv8 输出解析、逐类 NMS
│   ├── HelmetDecisionEngine.java      # 检查区规则、连续帧稳定判定（纯 Java 可单测）
│   └── Detection.java
├── data/{CloudConfig.java, VehicleTelemetry.java}
├── net/{IotdaClient.java, DispatchReporter.java}
└── ui/OverlayView.java
```
## 局域网对接接口
App 会向 `{局域网调度地址}/api/mine/helmet-events` 发送 `POST application/json`：
```json
{"deviceId":"PAD-01","verdict":"SUSPECTED_NO_HELMET","helmetCount":0,"headCount":1,"confidence":0.88,"source":"camera_live","timestamp":1798091000000}
```
- `source="camera_live"`：App 摄像头实机推理产生的稳定结论（事件变化时立即发，持续告警约每 5 秒心跳一次）。
- `source="test_fixture"`：点击“测试戴帽 / 测试无帽”产生。
- 这条链路只走电脑与平板之间的局域网，不经过 STM32、CAN 或华为云 IoTDA。
## 平板实机验收清单（待设备连接）
1. 安装 APK，确认与老师参考 App 图标/名称分开，启动后允许摄像头权限。
2. 看模型状态是否变为“模型运行中”，确认预览不黑屏、AI FPS 持续刷新。
3. 关闭再打开“模型检测”开关，确认后台分析确实停止/恢复，模型状态与开关一致。
4. 单人站在画面中央“头部检查区”内，分别测试戴帽、摘帽、侧身/遮挡、多人同时入镜，记录误报和漏报。
5. 电脑运行 `projects/mine-digital-twin` 的本地服务，设置正确局域网地址后，确认大屏收到 `camera_live` 来源事件。
6. 配置实体车 `Device ID` 和 Token，分别测试开灯、关灯，核对实体灯、云端 `lampSt` 与 App 回读一致后再录演示视频。
