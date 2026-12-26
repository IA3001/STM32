# 智慧矿卡 Android 车机

车机沿用 `com.mine.hmi` 工程的安全检测、驾驶任务、运行总览和控制页面。平板直接调用本组华为云 IoTDA 应用侧 HTTPS API 读取 `SmartCockpit` 设备影子，发送 `Light=ON/OFF`，并等待 STM32 上报新的 `lampSt`。

## 构建与安装

在本目录使用 JDK 17 和 Android SDK Platform 35。用 Android Studio 打开本目录，或设置 `JAVA_HOME`、`ANDROID_HOME` 后，在 Windows PowerShell 运行以下命令。macOS 和 Linux 使用 `./gradlew`。

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

平板需要 Android 11 或更高版本。APK 支持 `arm64-v8a` 和 `x86_64`。可在本机用 `deployment.example.properties` 复制出 `deployment.local.properties`，填写编译时的默认地址和 ID。Gradle 会把默认值打进 APK，因此建议各组共用从空默认值构建的 APK，再在平板上配置。

已安装旧版 `com.mine.hmi` 的平板使用原签名升级，以保留已有的设备配置。此前的最小联调 APK `com.miningtruck.hmi` 使用独立包名，在新版连接设置中填写一次本组配置。

## 配置本组设备

1. 在本组 IoTDA 中使用包含 `SmartCockpit` 服务和 `Light` 命令的产品，并注册本组实车。打开车机的「连接设置」，填写**应用侧 HTTPS 地址**、同一区域的**项目 ID**、**完整设备 ID**。需要指定实例路由时填写**实例 ID**。完整设备 ID 与本组 STM32 的部署配置一致。
2. 填入同项目且有设备影子查询、设备命令下发权限的 **IAM Token**，点「保存并连接」。地址和 ID 保存到平板的应用设置，覆盖 APK 默认值。Token 只在进程内存中使用，进程重启或 Token 过期后重新填写。
3. 检查设备 ID 和上报时间连续更新。点击「打开车灯」，等待新的 `lampSt=ON` 回读，并核对实体灯。平板开启自动时间。超时后直接检查设备状态。

在 [IAM 获取用户 Token](https://support.huaweicloud.com/api-iam/iam_30_0001.html) 时，将 `auth.scope.project.id` 设为本组项目 ID，取响应头 `X-Subject-Token` 的值填入车机。

## 安全帽检测

「安全检测」使用 CameraX 和 ONNX Runtime，内置旧车机验证过的 `helmet3_trained.onnx`。可以先运行「戴帽样图」「无帽样图」自检，再用平板摄像头试跑。仓库里的 [adas9.onnx](../models/exterior/adas9.onnx) 和 [helmet3.onnx](../models/exterior/helmet3.onnx) 是第二组另行提供的模型产物，本次 APK 继续使用旧车机的模型。

## 接入本组调度大屏

1. 在可信隔离演示网中运行第三组的 `python backend/server.py --lan`。平板设置「局域网调度地址」为 `http://大屏电脑局域网IP:8765`，再填写「大屏车辆编号」，默认值为 `TRUCK-01`。也可通过 `deployment.local.properties` 的 `DISPATCH_BASE_URL`、`DISPATCH_VEHICLE_ID` 设置构建默认值。
2. 在大屏派单，等本车进入「待确认发车」。打开平板安全检测页。大屏会显示本轮的平板摄像头结论，样图自检按「测试输入」标记。
3. 在大屏确认通道已清空，再在平板的「驾驶任务」页点「确认仿真发车」，核对大屏进入运输阶段。调度运单和车辆编号来自第三组仿真。

车机用 `GET /api/mine/state` 读取本车运单和检查轮次，用 `POST /api/mine/vision-events` 提交本轮检测结果，用 `POST /api/mine/approve` 确认仿真发车。只接入 IoTDA 车况和灯控时，可将局域网调度地址留空。

[更新进度的方法](../CONTRIBUTING.md) · [返回分工表](../README.md)
