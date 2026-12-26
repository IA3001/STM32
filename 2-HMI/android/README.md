# Kotlin 车机

车机用 Kotlin 和 Jetpack Compose 提供「车况、控制、设置」三个入口。宽屏左侧显示菜单，窄屏在底部显示菜单。实验 APK 使用独立包名 `com.miningtruck.experiment.hmi`，可以和 `course-archive` 标签中的课程版车机同时安装。

上手顺序是先运行本地样例，再导入本组配置，最后与板子验收氛围灯。相机和车内直连的分工见 [2-HMI 开发入口](../README.md)。

## 模块与通信

```text
车机设置 → 导入 deployment.local.properties → VehicleCloudViewModel
车况 / 控制界面 ↔ VehicleCloudViewModel ↔ IotdaVehicleSource ↔ Java SDK
Java SDK ↔ HTTPS ↔ IoTDA（设备影子、设备命令、回执）
IoTDA ↔ MQTT ↔ ESP8266 ↔ USART3 ↔ STM32 ↔ GPIO 灯效
```

Android 使用应用侧 HTTPS 接入地址，固件使用设备侧 MQTT 接入地址，两端以本组的完整设备 ID 对齐。升级 IoTDA SDK 时，重新验证平板上的鉴权、查询、命令和回执。 [华为云控制台取值指南](../../docs/iotda-console-guide.md#配置速查)

## 构建与运行

在 Android Studio 打开 `2-HMI/android/`，把 Gradle JDK 设为 17，在 SDK Manager 安装 Android SDK Platform 36。平板或模拟器使用 Android 11 及以上版本。在已配置 `JAVA_HOME` 和 Android SDK 路径的 PowerShell 中，也可从本目录执行下列构建和检查命令。

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

在 Android Studio 选择设备后运行 `app`，或安装 `app/build/outputs/apk/debug/app-debug.apk`。打开「矿卡车机 · 实验」。

- 在「车况」点「切换样例」，确认 `demo-truck-01` 的温度从 `23.4 °C` 变为 `24.1 °C`，采样时间和湿度同步改变。
- 切换到「控制」，确认页面显示「未连接车辆」，开灯和关灯按钮为禁用状态。「设置」显示本地样例和云端未配置的状态。
- 旋转设备后，确认保留所选菜单。切回「车况」时应继续显示之前选中的样例。

## 连接本组的华为云 IoTDA

同一个 APK 可供各组使用，各组分别导入自己的配置。请先在本组实例中创建产品、注册板子并记录完整设备 ID。车机通过华为云 IoTDA 应用侧 Java SDK `3.1.228` 调用 `ShowDeviceShadow`，读取 `SmartCockpit` 的 `reported` 中的 `Temp`、`Humi` 和上报时间。 [从零开通实例和创建产品](../../docs/iotda-console-guide.md#从零开通实例和创建产品)

### 平板导入什么，为什么有时限

平板通过 HTTPS 查询车况和下发命令，每个请求都需要华为云验证身份。先在电脑上用**所属华为云账号名、IAM 用户名和这个 IAM 用户的密码**获取 IAM 用户 Token，也就是响应头里的 `X-Subject-Token`。再用它向 IAM 换一组**临时 AK、临时 SK 和 Security Token**。这组三项加上本组连接参数，才是平板导入的 `deployment.local.properties`。导入时选择整个文件。

临时 AK 标识这组访问凭据，临时 SK 供 SDK 为请求签名，Security Token 随请求一起发给华为云。三项要取自**同一次响应**，权限取决于签发凭据的 IAM 身份。当前脚本申请 **12 小时**，从签发起算，实际到期时间看 `credential.expires_at`。这让平板只持有联调时段内可用的凭据，IAM 登录密码留在电脑端的登录步骤。

### 填写并导入配置

在 `2-HMI/android/` 从[模板](deployment.example.properties)复制本地文件。已有配置时直接编辑原文件。

```powershell
Copy-Item deployment.example.properties deployment.local.properties
```

| 配置项 | 从哪里取 |
| --- | --- |
| `IOTDA_APP_ENDPOINT` | 本组 IoTDA 实例的应用侧 HTTPS 根地址。车机接受 `.myhuaweicloud.com` 域名或其 `https://` 根地址，使用 443 端口。 |
| `IOTDA_REGION`、`IOTDA_PROJECT_ID` | 本组实例所在区域及其 IAM 项目 ID。区域示例为 `cn-north-4`。 |
| `IOTDA_INSTANCE_ID` | 本组 IoTDA 实例 ID，实例要求指定路由时填写。 |
| `IOTDA_DEVICE_ID` | 本组板子的完整设备 ID，与 STM32 配置一致。 |
| `IOTDA_TEMP_AK`、`IOTDA_TEMP_SK`、`IOTDA_SECURITY_TOKEN` | 有本组查询或命令权限的 IAM 身份取得的[临时凭据](#获取-iam-临时凭据)。 |

将填好的文件以 UTF-8（无 BOM）保存并传到平板，例如放到「下载」。在车机中进入「设置 → 导入 IoTDA 配置」，选择 `deployment.local.properties`。导入后车机会立即查设备影子，也可在「车况」点「刷新车况」。根据 IoTDA 设备影子核对设备 ID、温湿度和上报时间。标准版实例使用 SDK 自带的衍生签名。

`deployment.local.properties` 由 Git 忽略。选择「使用本地样例」会清掉车机内存里的云配置。切回云端或结束应用进程后，需要重新导入有效文件。用完后可删除平板上的文件副本，本机留一份供下次编辑。

### 临时凭据到期后怎么续

1. 在电脑上[重新获取临时凭据](#获取-iam-临时凭据)。车机目前由操作者手动更新。
2. 在原 `deployment.local.properties` 中一起替换 `IOTDA_TEMP_AK`、`IOTDA_TEMP_SK`、`IOTDA_SECURITY_TOKEN`。如果仍连接同一辆车，沿用文件里的地址和各项 ID。
3. 把更新后的文件传给平板，再点「设置 → 导入 IoTDA 配置」。同一个 APK 即可继续联调。

如果影子中尚无温湿度，先让有配套采样上报功能的设备上报再刷新。实验固件目前已接氛围灯命令，温湿度采样与属性上报待接入。遇到 HTTP 401 或 403，核对临时凭据有效期和操作权限。HTTP 404 时核对区域、实例、项目和设备 ID。

### 获取 IAM 临时凭据

1. 按[控制台指南的 IAM 表单](../../docs/iotda-console-guide.md#获取车机-iam-临时凭据)在 API Explorer 填写本组的 IAM 用户名、所属账号名、密码和项目 ID，从响应头复制 `X-Subject-Token`。
2. 在本机 PowerShell 调用 [`CreateTemporaryAccessKeyByToken`](https://support.huaweicloud.com/api-iam/iam_04_0002.html)，把上一步的 IAM 用户 Token 放进 `X-Auth-Token`，将 `duration_seconds` 设为 `43200`（12 小时）。下面以华北-北京四为例，其他组替换为本组区域的 IAM 终端节点。API Explorer 在线调试会自动使用当前网页登录账号的身份，接口优先采用请求头中的 Token。

   ```powershell
   $iamToken = Read-Host '粘贴本组 IAM 用户的 X-Subject-Token' -AsSecureString
   $tokenHeader = [System.Net.NetworkCredential]::new('', $iamToken).Password
   $body = @{ auth = @{ identity = @{ methods = @('token'); token = @{ duration_seconds = 43200 } } } } | ConvertTo-Json -Depth 5
   try {
       $credential = (Invoke-RestMethod -Method Post `
           -Uri 'https://iam.cn-north-4.myhuaweicloud.com/v3.0/OS-CREDENTIAL/securitytokens' `
           -Headers @{ 'X-Auth-Token' = $tokenHeader } `
           -ContentType 'application/json' -Body $body).credential
       ([DateTimeOffset]$credential.expires_at).ToLocalTime().ToString('yyyy-MM-dd HH:mm:ss zzz')
   } finally {
       Remove-Variable iamToken, tokenHeader
   }
   ```

3. 上一步会显示换算成电脑本地时区的到期时间，并把响应保存在当前 PowerShell 窗口的 `$credential` 中。在本机分别查看 `$credential.access`、`$credential.secret` 和 `$credential.securitytoken`，填入 `IOTDA_TEMP_AK`、`IOTDA_TEMP_SK` 和 `IOTDA_SECURITY_TOKEN`。填完用 `Remove-Variable credential` 清理临时变量。IoTDA 权限由 IAM 用户或委托本身决定，临时凭据接口的 `policy` 参数仅对 OBS 生效。

下载离线文档后，在本机 `docs/dev/` 下的《统一身份认证服务 IAM API 参考》中搜索「获取用户 Token」和「通过 Token 获取临时访问密钥」。 [IAM 临时凭据 API](https://support.huaweicloud.com/api-iam/iam_04_0002.html)

## 氛围灯控制

导入本组配置后，进入「控制」点击「开灯」或「关灯」。车机用同一个 SDK 客户端执行 `CreateCommand`，本组 IAM 联调用户需要命令下发权限。设备必须在线并处理 [`SmartCockpit.AmbientStrip` 命令](../../docs/ambient-strip.md)。页面显示最近一次操作的执行回执，若设备离线或回执不匹配，则显示未确认执行。

和固件组各做一次关灯和开灯，检查平板提示、USART1 上的处理日志和板上灯效。车机只有在回执的 `result_code=0`、`paras.on` 与请求布尔值一致时才显示确认。

## 代码入口

- [MainActivity.kt](app/src/main/java/com/miningtruck/experiment/hmi/MainActivity.kt) 启动 Compose 并应用车机主题。
- [VehicleDashboard.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleDashboard.kt) 定义菜单和面板，用 `rememberSaveable` 保存当前页面和样例下标。
- [VehicleReading.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleReading.kt) 定义车况读数和两条样例，对应大屏的 [`samples.ts`](../../3-Vue/src/telemetry/samples.ts)。
- [VehicleCloudViewModel.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleCloudViewModel.kt) 处理配置导入、读取、请求状态和确认结果。
- [IotdaVehicleSource.kt](app/src/main/java/com/miningtruck/experiment/hmi/IotdaVehicleSource.kt) 读取本地配置，通过官方 SDK 查询设备影子和下发命令，将响应转为界面数据。
- [strings.xml](app/src/main/res/values/strings.xml) 保存 UTF-8 界面文字和单位格式。
