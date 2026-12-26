# Kotlin 车机 · 第一屏

用 Kotlin 和 Jetpack Compose 显示[大屏第一课](../../3-Vue/README.md)的两条矿卡温湿度样例。实验 APK 使用独立包名 `com.miningtruck.experiment.hmi`，可以和 `master` 的车机同时安装。

## 构建与运行

在 Android Studio 打开本目录，使用 JDK 17 和 Android SDK Platform 36。平板或模拟器使用 Android 11 及以上版本。在已经配置 `JAVA_HOME` 和 Android SDK 的 PowerShell 中也可构建。

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

在 Android Studio 选择设备后运行 `app`，或安装 `app/build/outputs/apk/debug/app-debug.apk`。打开「矿卡车机 · 实验」并点「切换样例」，检查 `demo-truck-01` 的温度从 `23.4 °C` 变为 `24.1 °C`，采样时间和湿度同步改变。旋转设备后，检查页面保留当前样例。

## 从数据写到界面

1. [VehicleReading.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleReading.kt) 用 `data class` 定义一条车况读数，再写两条样例。它对应大屏的 [`telemetry.ts`](../../3-Vue/src/telemetry.ts)。
2. [MainActivity.kt](app/src/main/java/com/miningtruck/experiment/hmi/MainActivity.kt) 用 `setContent` 启动 Compose。页面用 `rememberSaveable` 保存当前样例下标，点击按钮改变下标，Compose 随之重绘读数。
3. [strings.xml](app/src/main/res/values/strings.xml) 保存 UTF-8 界面文字和单位格式。修改第二条样例的温度，重新安装后验证只有第二条变动。

这版使用本地样例。接入 IoTDA 时，先验证 SDK 和鉴权方案，再把成功返回的设备影子转换为 `VehicleReading`。
