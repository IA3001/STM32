# 2-HMI · Android 车机与识别

车机组负责平板上的车况、控制和反馈，以及后续的相机识别。`main` 的运行入口是 [`2-HMI/android/`](android/README.md)，车机经 HTTPS 直连 IoTDA。课程版的 `2-HMI/backend/` 保存在 `course-archive` 标签。Windows 上的 CAN 台架由 [STM32 模拟器](../1-STM32/can-simulator/README.md) 独立运行。车况字段、命令和孪生服务接口以[跨端协议契约](../docs/smartmine-contract.md)为准。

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
| 平板 ↔ Vue 仿真 | 演示模式计划使用同一辆虚拟矿卡的驾驶舱和前方道路两路画面。实车模式对应平板前摄和后摄，具体取景由平板安装位置决定。 |
| 平板 ↔ 数字孪生服务 | `TwinClient` 每 5 秒向 `TWIN_SERVER_URL` 提交心跳并取回当前调度任务，向 `/api/v1/trucks/{truck_id}/events` 上报 `DetectionEvent`；服务运行模式由 `/api/v1/health` 读取。 |

## 车机组接下来做什么

1. 先把离线样例、云端影子查询、五条命令回执和孪生心跳分别跑通。用同一辆车的设备 ID 核对查询、命令和串口日志。
2. 在「驾驶视觉」页接入 ONNX 视觉流水线（见 [Spec #1](https://github.com/IA3001/STM32/issues/1) 与 #7），通过 `VehicleCloudViewModel.reportDetectionEvent` 上报 `DetectionEvent`，并写入该页预留的预警横幅槽位。
3. 在同一识别流程里接入实拍和仿真两种画面来源。先和大屏组用双路画面验证车号、时间和取景，再依据课程要求和模型能力挑选可演示的动作或道路事件。

[总项目通信架构](../README.md#通信架构) · [氛围灯接口](../docs/ambient-strip.md) · [Vue 镜头与演示模式](../3-Vue/README.md#大屏组接下来做什么)
