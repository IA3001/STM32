# Kotlin 车机

车机用 Kotlin 和 Jetpack Compose 提供「驾驶视觉、车况总览、车辆控制、设置与连接」四个 Tab。宽屏左侧显示菜单，窄屏在底部显示菜单。实验 APK 使用独立包名 `com.miningtruck.experiment.hmi`，可以和 `course-archive` 标签中的课程版车机同时安装。

上手顺序是先运行本地样例，再导入本组配置，最后与板子验收氛围灯和五条 `SmartCockpit` 命令、以及孪生服务心跳。相机和车内直连的分工见 [2-HMI 开发入口](../README.md)。

## 模块与通信

```text
车机设置 → 导入 deployment.local.properties → VehicleConfigStore（SharedPreferences）
四页面 ↔ VehicleCloudViewModel ↔ VehicleGateway ↔ IotdaVehicleGateway ↔ 华为云 Java SDK
   │                            └─────────────↔ TwinClient ↔ 孪生服务 HTTP（心跳 / 事件 / health）
   └─ 离线样例模式：SampleVehicle 按契约本地模拟五条命令
Java SDK ↔ HTTPS ↔ IoTDA（设备影子、设备命令、回执）
IoTDA ↔ MQTT ↔ ESP8266 ↔ USART3 ↔ STM32 ↔ GPIO 灯效与车端状态
```

Android 使用应用侧 HTTPS 接入地址，固件使用设备侧 MQTT 接入地址，两端以本组的完整设备 ID 对齐。车机通过应用侧 Java SDK `3.1.228` 的 `ShowDeviceShadow` 读取 `SmartCockpit` 影子的 10 个属性，通过 `CreateCommand` 下发五条命令（`AmbientStrip`、`CarEnable`、`VehicleMotion`、`ActuatorAction`、`EdgePolicy`），并按[契约 2.10](../../docs/smartmine-contract.md#210-应用侧调用与-iotda-错误)映射错误。升级 IoTDA SDK 时，重新验证平板上的鉴权、查询、命令和回执。 [华为云控制台取值指南](../../docs/iotda-console-guide.md#配置速查)

## 构建与运行

在 Android Studio 打开 `2-HMI/android/`，把 Gradle JDK 设为 17，在 SDK Manager 安装 Android SDK Platform 36。平板或模拟器使用 Android 11 及以上版本。在已配置 `JAVA_HOME` 和 Android SDK 路径的 PowerShell 中，也可从本目录执行下列构建和检查命令。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

在 Android Studio 选择设备后运行 `app`，或安装 `app/build/outputs/apk/debug/app-debug.apk`。打开「矿卡车机 · 实验」。

- 在「车况总览」点「切换样例」，确认 `demo-truck-01` 的温度从 `23.4 °C` 变为 `24.1 °C`，光照、车速、风扇、装卸模式、功能灯掩码和采样时间同步改变。
- 切换到「车辆控制」，离线样例模式下点「开灯」「解锁动力」「前进」「装料」「声光告警」等按钮，确认回执显示「车辆已确认」，并回「车况总览」看到对应属性与功能灯掩码变化；未解锁时点「前进」显示「车辆拒绝执行（result_code=2）」。
- 切换到「驾驶视觉」，可在「检测场景」切换 `ADAS` / `DMS` / `HELMET`，预警横幅槽位显示「暂无预警」。实际视觉流水线见 [2-HMI 开发入口](../README.md)。
- 在「设置与连接」确认数据来源、云端连接、车号、孪生连接和模式；清空配置后回到本地样例。
- 旋转设备后，确认保留所选菜单。切回「车况总览」时应继续显示之前选中的样例。

### 单元测试

`:app:testDebugUnitTest` 为纯 JVM 测试，不依赖真实云端、孪生服务或平板。测试覆盖：

| 测试类 | 验什么 |
| --- | --- |
| `VehicleConfigStoreTest`、`VehicleConfigImportTest` | `SharedPreferences` 键值存取、导入属性文件校验、清空后回到样例 |
| `ShadowParserTest` | `SmartCockpit` 影子 10 个属性、首个采样前缺温湿度、字符串数值、越界与类型异常 |
| `VehicleCommandTest` | 五条命令的契约报文与范围校验、`result_code` 与 `paras` 回显判定、超时、离线、拒绝与未确认 |
| `SampleVehicleGatewayTest` | 离线样例对五条命令的状态模拟 |
| `TwinClientTest` | 本地 HTTP 测试服务上的 `health`、心跳（路径、请求体、任务解析）与 `DetectionEvent` 上报、非 2xx 错误包络与不可达 |

## 连接本组的华为云 IoTDA

同一个 APK 可供各组使用，各组分别导入自己的配置。请先在本组实例中创建产品、注册板子并记录完整设备 ID。 `SmartCockpit` 的 10 个属性与五条命令见[契约第 2 节](../../docs/smartmine-contract.md#2-iotda-物模型smartcockpit)。 [从零开通实例和创建产品](../../docs/iotda-console-guide.md#从零开通实例和创建产品)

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
| `TWIN_SERVER_URL` | 可选。孪生服务根地址（不带 `/api/v1`），如 `http://192.168.1.20:8000`。不填则只连 IoTDA。 |
| `TRUCK_ID` | 可选。车号，默认 `DEMO-01`；契约 v0.2 只有 `DEMO-01` 与 `SIM-02`。 |

将填好的文件以 UTF-8（无 BOM）保存并传到平板，例如放到「下载」。在车机中进入「设置与连接 → 导入配置」，选择 `deployment.local.properties`。导入后车机会立即查设备影子，并在 `TWIN_SERVER_URL` 已填时开始每 5 秒发送车机心跳。也可在「车况总览」点「刷新车况」。根据 IoTDA 设备影子核对设备 ID、10 个车况属性和上报时间。标准版实例使用 SDK 自带的衍生签名。

配置保存在 `SharedPreferences`（`smartmine_config`）中，重启应用后保留，退出应用进程不需要重新导入。选择「清空配置并切回样例」会清掉本机所有配置并回到离线样例模式；用完后可删除平板上的文件副本，本机留一份供下次编辑。

### 临时凭据到期后怎么续

1. 在电脑上[重新获取临时凭据](#获取-iam-临时凭据)。车机目前由操作者手动更新。
2. 在原 `deployment.local.properties` 中一起替换 `IOTDA_TEMP_AK`、`IOTDA_TEMP_SK`、`IOTDA_SECURITY_TOKEN`。如果仍连接同一辆车，沿用文件里的地址和各项 ID。
3. 把更新后的文件传给平板，再点「设置与连接 → 导入配置」。同一个 APK 即可继续联调。

如果影子中尚无温湿度，先让有配套采样上报功能的设备上报再刷新。v0.2 固件在订阅后上报逻辑状态；真实传感器未接入时不报温湿度。遇到 HTTP 401 或 403，核对临时凭据有效期和操作权限。HTTP 404 时核对区域、实例、项目和设备 ID。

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

## 车辆控制与回执

导入本组配置后进入「车辆控制」，可下发五条 `SmartCockpit` 命令，本组 IAM 联调用户需要命令下发权限：

| 分组 | 按钮与命令 | 契约 |
| --- | --- | --- |
| 氛围灯 | 开灯 / 关灯 → `AmbientStrip` | [2.4](../../docs/smartmine-contract.md#24-ambientstrip) |
| 动力 | 解锁动力 / 急停锁死 → `CarEnable` | [2.5](../../docs/smartmine-contract.md#25-carenable) |
| 点动 | 前进 / 倒车 / 左转 / 右转 / 停车 → `VehicleMotion` | [2.6](../../docs/smartmine-contract.md#26-vehiclemotion) |
| 装卸与告警 | 装料 / 卸料 / 声光告警 / 解除告警 → `ActuatorAction` | [2.7](../../docs/smartmine-contract.md#27-actuatoraction) |
| 边缘策略 | 默认策略 / 坡道限速 40% → `EdgePolicy` | [2.8](../../docs/smartmine-contract.md#28-edgepolicy) |

车机只有在回执 `result_code=0` 且 `paras` 与下发参数完全相等时才显示「车辆已确认」。`result_code` 为 1 或 2 显示「车辆拒绝执行（result_code=…）」；`IOTDA.014016` / `IOTDA.014112` 显示设备离线；`IOTDA.014111` 显示 20 秒无回执；HTTP 401/403/404 显示对应鉴权与设备错误。离线样例模式不连云端，由 `SampleVehicle` 按[契约 4.1](../../docs/smartmine-contract.md#41-安全锁运动看门狗与-safetyhold) 的车端语义在本地响应命令并回显，便于在没有板子时验证交互。

和固件组项目一起验收时，用同一设备 ID 核对平板提示、USART1 日志、IoTDA 影子的 10 个属性与板上灯效。车机只负责发命令和判定回执，不代替实物验收。

## 孪生服务联动

配置 `TWIN_SERVER_URL` 与 `TRUCK_ID` 后，车机通过 `TwinClient` 以 HTTP 调用孪生服务：

- 启动时 `GET /api/v1/health` 显示服务运行模式（`mock` / `live`）；
- 每 5 秒 `POST /api/v1/trucks/{truck_id}/heartbeat`，上报当前场景与画面来源，并把响应里的当前任务显示在「车况总览 → 当前调度任务」；
- 视觉流水线通过 `VehicleCloudViewModel.reportDetectionEvent(event)` 调用 `POST /api/v1/trucks/{truck_id}/events` 上报 `DetectionEvent`（见[契约 6.5 与 9](../../docs/smartmine-contract.md#65-ai-检测事件上报-post-apiv1truckstruck_idevents)），成功后刷新心跳与任务横幅。

车机不做孪生服务鉴权（服务仅在本机或可信局域网使用），`TWIN_SERVER_URL` 未填时只显示「未配置孪生服务」。`Application` 已允许明文 HTTP 以便连接局域网孪生服务，真实云访问仍走 HTTPS。

## 代码入口

- [MainActivity.kt](app/src/main/java/com/miningtruck/experiment/hmi/MainActivity.kt) 启动 Compose 并应用车机主题。
- [VehicleDashboard.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleDashboard.kt) 定义四个 Tab 和面板，用 `rememberSaveable` 保存当前页面；「驾驶视觉」预留预警横幅、场景切换和画面来源入口。
- [VehicleCloudViewModel.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleCloudViewModel.kt) 处理配置导入与持久化、影子读取、五条命令回执、样例模拟、心跳与事件上报。
- [VehicleConfig.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleConfig.kt) 定义 `VehicleConfig`、`KeyValueStore`、`VehicleConfigStore` 和属性文件校验。
- [PrefsKeyValueStore.kt](app/src/main/java/com/miningtruck/experiment/hmi/PrefsKeyValueStore.kt) 用 `SharedPreferences` 实现 `KeyValueStore`。
- [VehicleGateway.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleGateway.kt) 定义 `VehicleGateway` 抽象与结果类型；[IotdaVehicleGateway.kt](app/src/main/java/com/miningtruck/experiment/hmi/IotdaVehicleGateway.kt) 通过官方 SDK 查询影子和下发命令。
- [ShadowParser.kt](app/src/main/java/com/miningtruck/experiment/hmi/ShadowParser.kt) 解析 `SmartCockpit` 影子的全部 10 个属性。
- [VehicleCommand.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleCommand.kt) 定义五条命令的参数校验、契约报文与回执判定。
- [TwinClient.kt](app/src/main/java/com/miningtruck/experiment/hmi/TwinClient.kt) 调用孪生服务的 `health`、心跳和 `DetectionEvent` 接口。
- [SampleVehicle.kt](app/src/main/java/com/miningtruck/experiment/hmi/SampleVehicle.kt) 是离线样例模式下实现 `VehicleGateway` 的本地模拟；[VehicleSamples.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleSamples.kt) 定义两条样例读数。
- [strings.xml](app/src/main/res/values/strings.xml) 保存 UTF-8 界面文字和单位格式。
