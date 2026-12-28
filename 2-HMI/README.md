# 2-HMI · Android 车机与识别

车机组负责车况、车辆控制反馈、相机与合成样本的三场景识别。实验车机的运行入口是 [`2-HMI/android/`](android/README.md)，车机经 HTTPS 直连 IoTDA，并可通过 HTTP 连接本机孪生服务。课程版的 `2-HMI/backend/` 保存在 `course-archive` 标签。Windows 上的 CAN 台架由 [STM32 模拟器](../1-STM32/can-simulator/README.md) 独立运行。车况字段、命令和孪生服务接口以[跨端协议契约](../docs/smartmine-contract.md)为准。

## 第一次运行

1. 在 Android Studio 打开 `2-HMI/android/`，按[构建与运行](android/README.md#构建与运行)配置 Gradle JDK 和 Android SDK，再选择平板或模拟器运行 `app`。
2. 打开「矿卡车机 · 实验」，在「车况总览」切换两条样例，确认温度、湿度、光照、车速、风扇、装卸模式、功能灯掩码和采样时间更新；在「车辆控制」离线模拟五条命令的回执。
3. 和固件组联调时，[为车机填写并导入本组配置](android/README.md#填写并导入配置)。先查设备影子，再用「车辆控制」验收五条 `SmartCockpit` 命令；需要孪生服务时填写 `TWIN_SERVER_URL` 与 `TRUCK_ID`。

## 车机有哪些链路

| 链路 | 当前职责与进度 |
| --- | --- |
| Android ↔ IoTDA | 通过华为云应用侧 Java SDK 的 `ShowDeviceShadow` 读取 `SmartCockpit` 影子 10 个属性，通过 `CreateCommand` 下发五条命令并按 `result_code` 与 `paras` 回显判定设备回执。 |
| IoTDA ↔ 本车 STM32 | 由固件组通过 ESP8266、MQTT 和 UART 实现。Android 使用同一完整设备 ID。 |
| 平板 ↔ 本车 STM32 | 直连是后续车内通信方案。先验证平板 USB Host、转接器兼容性和同时供电，再约定板端标识、心跳和状态接口。 |
| 平板 ↔ Vue 仿真 | 驾驶视觉页已提供现实/孪生 × 前摄/后摄 2×2 画面源选择；孪生前摄对应驾驶舱 CAB、后摄对应前方道路 ROAD（`VirtualDualFrameSource`），跨设备实时取流仍待大屏组按 #12/#16 接入。现实模式使用平板前摄和后摄。 |
| 平板 ↔ 数字孪生服务 | `TwinClient` 每 5 秒向 `TWIN_SERVER_URL` 提交心跳并取回当前调度任务，向 `/api/v1/trucks/{truck_id}/events` 上报 `DetectionEvent`；服务运行模式由 `/api/v1/health` 读取。 |

## 小组融合

车况总览显示速度百分比、环境四项和五阶段任务。真实氛围灯设备确认后，在车况总览刷新，核对晚于发送和前一采样的同值影子。回执和影子分别显示。

「驾驶视觉」的模型开关对各场景独立生效。安全帽默认使用第二组模型，矿道和驾驶监测保留原权重作为默认值。[两组来源和回放验收](../docs/team-integration.md)

## 驾驶视觉（单引擎多模型 ONNX）

「驾驶视觉」页已接入统一推理入口 `YoloOnnxEngine`（320×320 letterbox、灰边 114、`/255`、RGB→CHW，输出 `[1,4+C,2100]` 解码与逐类 NMS），通过 `VisionScenario` 配置表驱动三个场景：

| 场景 | 模型与资产 | 类别与规则 | 事件 |
| --- | --- | --- | --- |
| `HELMET` 安全帽 | `assets/helmet11.onnx` 或 `assets/helmet3_trained.onnx` | `helmet/head/person`；完整单人画面连续三帧疑似未戴才告警 | `NO_HELMET`，固定 `CRITICAL` |
| `ADAS` 矿道 | `assets/adas9.onnx` | 9 类道路目标；框高法单目测距 `d=0.8×图宽×H/框高`（行人 1.65 m / 车 1.5 m / 动物 0.6 m，框高 <0.04×图宽跳过），`<5 m` `CRITICAL`、`<10 m` `HIGH`，10–20 m 仅框底落入下 1/3 时 `HIGH`，近处低风险类别按位置加权 | `ADAS_COLLISION_RISK`，`HIGH`/`CRITICAL` |
| `DMS` 驾驶 | `assets/dms6_best.onnx` | `Open Eye/Closed Eye/Cigarette/Phone/Seatbelt`；`Phone` `CRITICAL`，`Closed Eye`/`Cigarette` 及“有眼部框但未见 `Seatbelt`” `HIGH` | `DMS_DRIVER_ALERT`，`HIGH`/`CRITICAL` |

- 场景判定后经 `VisionDebouncer` 按契约 [9] 语义做连续帧确认（`HELMET=3`、`ADAS=5`、`DMS=5`）与冷却抑制（`3000/5000/4000 ms`），`occurred_at` 取连续命中第一帧，事件 `event_id` 为 UUID v4；`suppressed_count` 为该次事件前被冷却抑制的次数。满足确认且冷却结束的 `HIGH`/`CRITICAL` 事件由 `VisionController` 触发本地蜂鸣/震动（`ToneGenerator` + `Vibrator`，需 `VIBRATE` 权限），并通过 `VehicleCloudViewModel.submitDetectionEvent` 调用 `TwinClient` 上报孪生服务（触发 `SAFETY_HOLD`）；写入 `visionAlert` 横幅。
- `FrameSource` 抽象：`SampleFrameSource` 回放内置样本图（`assets/samples/`），`CameraFrameSource` 接收 CameraX `ImageAnalysis` 实时帧（`RGBA_8888`、KEEP_ONLY_LATEST，页面按需请求 `CAMERA` 权限并只绑定显式选择的朝向），`VirtualDualFrameSource` 按当前选择的 CAB/ROAD 车道消费孪生帧，标记 `frame_source=twin`。驾驶视觉页提供现实/孪生 × 前摄/后摄 2×2 控件，切换不改变场景、模型开关、车辆和任务；无可用画面时显示具体来源状态，不静默回退。测试图回放是显式离线入口，可完整演示检测框、告警横幅与事件上报。
- 模型与样本：七份 ONNX 随应用资产以 `ZIP_STORED` 打包，内置样本含原有插画及第二组合成回放图，不是现场照片或模型精度评估数据。来源与回放方式见 [Android README](android/README.md#驾驶视觉与视觉模型)，本轮软件证据及真机待测项见 [#10 回归记录](../docs/t9-regression.txt)。

## 车机组接下来做什么

1. 先把离线样例、云端影子查询、五条命令回执和孪生心跳分别跑通。用同一辆车的设备 ID 核对查询、命令和串口日志。
2. 用各组平板和真机相机实测三场景的推理延迟、取景与准确率，并和固件组/大屏组核对 `DetectionEvent` 上报后的 `SAFETY_HOLD` 联动；当前 JVM 测试只覆盖纯逻辑与假 HTTP 上报，真机 CameraX 与原生 ONNX Runtime 推理需实机验收。
3. 在同一识别流程里接入实拍和仿真两种画面来源。先和大屏组用双路画面验证车号、时间和取景，再依据课程要求和模型能力挑选可演示的动作或道路事件。

[总项目通信架构](../README.md#通信架构) · [氛围灯接口](../docs/ambient-strip.md) · [Vue 镜头与演示模式](../3-Vue/README.md#大屏组接下来做什么)
