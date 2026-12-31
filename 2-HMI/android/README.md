# Kotlin 车机

车机用 Kotlin 和 Jetpack Compose 提供「驾驶视觉、车况总览、车辆控制、设置与连接」四个 Tab。宽屏左侧显示菜单，窄屏在底部显示菜单。实验 APK 使用独立包名 `com.miningtruck.experiment.hmi`，可以和 `course-archive` 标签中的课程版车机同时安装。

上手顺序是先运行本地样例，再导入本组配置，最后和板子联调 `SmartCockpit` 命令及孪生服务心跳。相机和车内直连的分工见 [2-HMI 开发入口](../README.md)。

## 模块与通信

```text
车机设置 → 导入 deployment.local.properties → VehicleConfigStore（SharedPreferences）
四页面 ↔ VehicleCloudViewModel ↔ VehicleGateway ↔ IotdaVehicleGateway ↔ 华为云 Java SDK
   │                            └─────────────↔ TwinClient ↔ 孪生服务 HTTP（心跳 / 事件 / health）
   └─ 离线样例模式：SampleVehicle 按契约本地模拟车辆命令
Java SDK ↔ HTTPS ↔ IoTDA（设备影子、设备命令、回执）
IoTDA ↔ MQTT ↔ ESP8266 ↔ USART3 ↔ STM32 ↔ GPIO 灯效与车端状态
```

Android 使用应用侧 HTTPS 接入地址，固件使用设备侧 MQTT 接入地址，两端以本组的完整设备 ID 对齐。车机通过应用侧 Java SDK `3.1.228` 的 `ShowDeviceShadow` 读取 `SmartCockpit` 影子的基础车况及可选蜂鸣器状态，通过 `CreateCommand` 下发命令，并按[契约 2.10](../../docs/smartmine-contract.md#210-应用侧调用与-iotda-错误)映射错误。升级 IoTDA SDK 时，重新验证平板上的鉴权、查询、命令和回执。 [华为云控制台取值指南](../../docs/iotda-console-guide.md#配置速查)

## 构建与运行

在 Android Studio 打开 `2-HMI/android/`，把 Gradle JDK 设为 17，在 SDK Manager 安装 Android SDK Platform 36。平板或模拟器使用 Android 11 及以上版本。在已配置 `JAVA_HOME` 和 Android SDK 路径的 PowerShell 中，也可从本目录执行下列构建和检查命令。

```powershell
.\gradlew.bat :app:clean :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

独立工作树只需 Android Studio 生成的 `local.properties`（`sdk.dir`）或已配置的 Android SDK 路径，无需部署配置。检查 APK 内七份 ONNX 都是 `ZIP_STORED`；见 [#10 软件结果与真机检查栏](../../docs/t9-regression.txt)。

在 Android Studio 选择设备后运行 `app`，或安装 `app/build/outputs/apk/debug/app-debug.apk`。打开「矿卡车机 · 实验」。

孪生启用 [#80 实车控制权交接](../../docs/issue-80-drive-handoff.md)后，车辆控制页可登录现场驾驶员，接收确认请求、停车交接或收回控制权。车机使用已配置的孪生 HTTPS 地址。本机台架开启四位驾驶码后，在大屏点选本车，点击眼睛查看四位数字。在「车辆控制」输入这一个驾驶码，保留开头的零，点「登录」。点「用长码」可兼容原现场驾驶员或安全员访问码。USB 重新连通后，车机会通过心跳重新检查孪生支持的登录方式。切页后在当前进程和同一配置下可继续查看状态，原驾驶窗口离场时请求停车。

## 一键运行脚本（真机）

在 PowerShell 或 CMD 中直接执行 `2-HMI/android/` 下的脚本，可自动构建 Debug APK、安装到已连接的平板并启动 `MainActivity`：

```powershell
.\START.ps1
```

脚本会从 `-SdkDir`、`local.properties` 的 `sdk.dir`、`ANDROID_HOME`/`ANDROID_SDK_ROOT`、PATH 中的 `adb.exe` 或 `%LOCALAPPDATA%\Android\Sdk` 查找 Android SDK 和 `adb.exe`。未写 `local.properties` 时也会自动把找到的 SDK 路径传给 Gradle。

APK 就绪后，脚本自动选择唯一一台在 `adb devices` 中处于 `device` 状态的设备。没有可用目标时最多等待约 5 秒，方便平板短暂掉线后重连。有多台可用设备时，用 `-Serial` 指定目标，从仓库根目录运行 `START-ALL.ps1` 时则用 `-AndroidSerial`。

常用参数：

| 参数 | 作用 |
| --- | --- |
| `-Serial <序列号>` | 多台设备同时连接时指定目标平板 |
| `-SdkDir <路径>` | 显式指定 Android SDK 目录（无 `local.properties` 或环境变量时使用） |
| `-SkipBuild` | 跳过 Gradle 构建，直接安装现有 Debug APK |
| `-NoLaunch` | 只安装，不启动应用 |
| `-NoCameraPermission` | 不自动授予相机权限 |
| `-Logcat` | 持续监听已连接设备的 `adb logcat` 输出 |

示例：

```powershell
.\START.ps1 -Serial 6c000c89b24088d1c18
.\START.ps1 -SkipBuild
.\STOP.ps1 -Serial 6c000c89b24088d1c18
.\START.ps1 -Logcat -Serial 6c000c89b24088d1c18
```

`STOP.ps1` 只停止已安装的车机应用，不构建或安装。首次使用需在平板打开 USB 调试并允许电脑调试授权；多设备且未指定 `-Serial`、设备未解锁或构建失败时，脚本会给出明确提示并以非零退出。脚本不写入或提交任何 IoTDA 配置，凭据仍由平板本地导入。

统一管理大屏使用 `tools/build_android.ps1` 调用同一个 Gradle wrapper 只构建 Debug APK，不连接平板。它会按 `-SdkDir`、`local.properties`、`ANDROID_HOME`/`ANDROID_SDK_ROOT`、PATH 中的 `adb.exe` 和默认 SDK 目录顺序寻找 Android SDK。

- 在「车况总览」点「切换样例」，确认 `demo-truck-01` 的温度从 `23.4 °C` 变为 `24.1 °C`，光照、车速、风扇、装卸模式、功能灯掩码和采样时间同步改变。
- 切换到「车辆控制」，离线样例模式下点「开灯」「解锁动力」「前进」「装料」「声光告警」等按钮，核对固定状态栏里的最近命令、回执和模拟回读，再回「车况总览」核对对应属性与功能灯掩码。动力锁定时点「前进」，状态栏显示「车辆拒绝（2）」，详情显示完整拒绝码。
- 切换到「驾驶视觉」，页面顶部是 2×2 画面源控件：现实/孪生 × 前摄/后摄（现实前摄、现实后摄、孪生前摄=驾驶舱 CAB、孪生后摄=前方道路 ROAD）。检测能力区现在是 ADAS / DMS / HELMET 三个独立开关，可同时启用；统一模型状态区显示固定 production baseline 的版本、输入/输出格式、加载状态和失败原因。切换模式或朝向不会改变当前识别场景、模型开关、车辆和当前任务。所选来源无帧时页面显示具体来源断开/等待提示，不会静默切到其他来源。验收时依次点选四个组合并至少热切换两次，核对顶部来源标识、心跳/事件中的 `scene_mode`/`camera_facing` 与孪生服务车队展示一致；需要离线演示时可显式点「测试图回放（离线）」，再选「ADAS 矿道」「DMS 驾驶」「HELMET 安全帽」切换场景，首张图分别演示近距行人、闭眼和未戴安全帽。看到检测框与置信度后，等待连续命中触发声光提示与事件上报。现实模式需要授予相机权限；模拟器无相机时请使用测试图回放或等待孪生推送。详见[驾驶视觉与视觉模型](#驾驶视觉与视觉模型)。
- 在「设置与连接」确认数据来源、云端连接、车号、孪生连接和模式；清空配置后回到本地样例。
- 旋转设备后，确认保留所选菜单。切回「车况总览」时应继续显示之前选中的样例。

### 车况总览单屏与影子刷新

总览顶部显示数据来源、最近一次影子查询状态和设备上报时间（UTC）。云端模式可点「刷新车况」，或在「自动刷新」中选关闭、1、5、15、30 或 60 秒。首次默认 15 秒，档位即时生效并保存在本机。离线模式可点「切换样例」。

自动查询只在云端模式、总览可见且应用在前台时触发。从上一次总览查询结束开始计时，返回总览时若已到期就立即查一次。手动刷新、自动刷新和命令后的影子回读串行查询，查询中保留读数，换配置后丢弃旧设备的响应。关闭自动刷新后可继续手动查询。

网络失败或设备影子暂缺属性时，保留这个设备最近一次有效读数和上报时间，可手动重试或等待下一周期。相同、更早或不可比较的上报时间不会覆盖已有读数。收到鉴权或设备配置错误后暂停自动查询，核对凭据、项目、实例和设备 ID，可重新导入或手动重试。灯态仍以命令回执和更新的同值影子分别核对。

验收时分别记录以下结果。

| 环境 | 操作和应看到的结果 |
| --- | --- |
| 离线样例 | 横屏和竖屏都能点到「切换样例」和「详情」，拖动总览时页面不移动。切换样例后读数和采样时间更新，详情可读取完整设备 ID 和灯掩码。记录 APK 版本、平板型号、系统栏和导航扣除后的可用宽高、字体缩放及两张首屏截图。 |
| 本地模拟 | 验证长任务 ID、五阶段进度、安全联锁、无任务和无有效车况仍能显示在首屏，详情显示完整 ID 和最近事件。慢请求期间触发手动刷新或切换档位，最后只接收同一配置的查询结果。 |
| 本组 IoTDA | 选 1 秒或 5 秒档，观察一项安全可变的车况读数和设备上报时间随上报更新。选「关闭」，等待新的设备上报，再用「刷新车况」确认能读到。离页和退到后台期间停止定时触发，超期返回时应立即查询。记录档位、预期值和实际读数，使用独立的云端验收记录。 |

### 单元测试

`:app:testDebugUnitTest` 为纯 JVM 测试，不依赖真实云端、孪生服务或平板。测试覆盖：

| 测试类 | 验什么 |
| --- | --- |
| `VehicleConfigStoreTest`、`VehicleConfigImportTest` | `SharedPreferences` 键值存取、导入属性文件校验、清空后回到样例 |
| `ShadowParserTest` | `SmartCockpit` 基础车况与可选蜂鸣器状态、首个采样前缺温湿度、字符串数值、越界与类型异常 |
| `ShadowRefreshTest` | 刷新档位默认值和持久化、前台截止时间、单查询和换配置隔离、历史影子、命令与灯态回读、查询失败和恢复 |
| `VehicleCommandTest` | 车辆命令的契约报文与范围校验、`result_code` 与 `paras` 回显判定、超时、离线、拒绝与未确认 |
| `SampleVehicleGatewayTest` | 离线车辆控制与蜂鸣器告警优先的状态模拟 |
| `TwinClientTest` | 本地 HTTP 测试服务上的 `health`、心跳（路径、请求体、任务解析、`scene_mode`/`camera_facing`）与 `DetectionEvent` 上报、非 2xx 错误包络与不可达 |
| `YoloOnnxEngineTest` | 320×320 letterbox 几何与 RGB(114) 填充、`/255`、RGB→CHW 预处理；`[4+C,N]` 解码到原图坐标；逐类 NMS 与置信度排序 |
| `VisionScenarioTest` | `HELMET` 头盔/裸头 IoU 去重与固定 `CRITICAL`；`ADAS` 框高法单目测距与 5/10/20 m 分级、近处加权；`DMS` 闭眼/手机/抽烟/缺安全带判定 |
| `VisionDebouncerTest` | `confirm_frames` 连续帧确认、冷却期抑制与 `suppressed_count`、`occurred_at` 取首帧 |
| `CameraScenarioBindingTest` | 按显式选择的朝向绑定相机，目标缺失时直接失败且不跨镜头回退 |
| `FrameSourceTest` | 样本回放选帧与帧号、相机最新帧与恢复、双路虚拟帧按所选车道消费与超时断开 |
| `SourceSelectionTest` | 2×2 四种组合的来源标识与孪生车道映射、热切换保留识别配置、显式测试图回放、无画面原因提示 |
| `VisionEventPipelineTest` | 合成模型输出 → 场景判定 → 防抖 → `DetectionEvent` 构造 → 假 HTTP 孪生服务（经真实 `TwinClient`）校验上报报文；2×2 热切换保留识别配置和事件来源字段、断帧恢复 |
| `RawImageSupportTest` | CameraX RGBA 行填充解析与 90/180/270° 旋转 |

## 连接本组的华为云 IoTDA

同一个 APK 可供各组使用，各组分别导入自己的配置。请先在本组实例中创建产品、注册板子并记录完整设备 ID。 `SmartCockpit` 属性与命令见[契约第 2 节](../../docs/smartmine-contract.md#2-iotda-物模型smartcockpit)。 [从零开通实例和创建产品](../../docs/iotda-console-guide.md#从零开通实例和创建产品)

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

### 一键刷新平板云端配置

不要手动找 API Explorer 或复制 Token。运行仓库里的工具：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass `
  -File tools/smartmine-config.ps1
```

它会自动打开并在终端显示三个入口：

- IAM 用户管理：<https://console.huaweicloud.com/iam/#/iam/users>
- 我的 API 凭证：<https://console.huaweicloud.com/iam/#/mine/apiCredential>
- API Explorer：<https://console.huaweicloud.com/apiexplorer/#/openapi/IAM/doc?api=KeystoneCreateUserTokenByPassword>

IAM 用户管理页用于确认 IAM 用户名、密码和 IoTDA 权限；API 凭证页用于确认当前账号和区域；API Explorer 只作为接口参考，工具会自动获取 `X-Subject-Token`，不要求手动复制。工具会读取平板已有连接配置，自动申请 12 小时临时凭据并推送配置文件；平板最后在「设置与连接 → 导入配置」选择 `Download/deployment.local.properties`。加 `-NoBrowser` 可禁止自动打开网页。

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

导入本组配置后进入「车辆控制」。本组 IAM 联调用户需要 `SmartCockpit` 命令下发权限。

| 分组 | 按钮与命令 | 契约 |
| --- | --- | --- |
| 氛围灯 | 开灯 / 关灯 → `AmbientStrip` | [2.4](../../docs/smartmine-contract.md#24-ambientstrip) |
| 动力 | 解锁动力 / 停车并锁定 → `CarEnable` | [2.5](../../docs/smartmine-contract.md#25-carenable) |
| 点动 | 前进 / 后退 / 左转 / 右转 / 停车 → `VehicleMotion` | [2.6](../../docs/smartmine-contract.md#26-vehiclemotion) |
| 装卸与告警 | 装料 / 卸料 / 声光测试（独立模式为声光告警）/ 解除告警 → `ActuatorAction`，解除后再关手动蜂鸣 | [2.7](../../docs/smartmine-contract.md#27-actuatoraction) |
| 蜂鸣器 | 开启蜂鸣器 / 关闭蜂鸣器 → `BuzzerControl` | [物模型](../../docs/smartmine-contract.md#2-iotda-物模型smartcockpit) |
| 边缘策略 | 默认策略 / 坡道限速 40% → `EdgePolicy` | [2.8](../../docs/smartmine-contract.md#28-edgepolicy) |

车机只有在回执 `result_code` 为 JSON 整数 0 且 `paras` 与下发参数的键、值和类型完全相等时才显示「车辆已确认」。格式错误或回显不一致时显示未确认，不代表车辆未执行。`result_code` 为 1 或 2 显示「车辆拒绝执行（result_code=…）」；`IOTDA.014016` / `IOTDA.014112` 显示设备离线；`IOTDA.014111` 显示 20 秒无回执；HTTP 401/403/404 显示对应鉴权与设备错误。离线样例模式不连云端，由 `SampleVehicle` 按[契约 4.1](../../docs/smartmine-contract.md#41-安全锁运动看门狗与-safetyhold) 的车端语义在本地响应命令并回显，便于在没有板子时验证交互。

动力命令收到 STM32 回执后，车机在后台查询新的属性采样，期间可以继续发送停车命令。短时前进后采到零速时显示「车况未采到短时运动」。验收时用同一设备 ID 核对平板提示、USART1 日志、IoTDA 属性和轮子的实物动作。

实机蜂鸣器要求板子运行支持 `BuzzerControl` 的固件，IoTDA 产品模型包含该命令与 `BuzzerEnabled`、`BuzzerActive`、`BuzzerAlarmActive`。点按一次后，车辆控制页分别显示命令回执和新采样结果。手动关闭只清除手动鸣响，正式告警仍显示「告警鸣响中」。验收时在板子旁确认点开后循环发声、点关后停止。

受控台架先更新 #112 固件。动力锁定、装卸空闲时点「声光测试」，五对灯常亮并鸣响，测试期间禁止解锁。点「解除告警」一次，车机先退出测试，再关闭手动蜂鸣。核对两步回执、空闲、无联锁和三个蜂鸣属性均为 false，再点一次应仍静音。第二步未确认时可单独点「关闭蜂鸣器」。真实安全事件由安全员解除，普通操作被拒后车机继续查询新影子，提示联锁状态。独立固件与离线样例仍用 ALARM 触发停车联锁。[声光测试契约](../../docs/smartmine-contract.md#41-安全锁运动看门狗与-safetyhold)

### 车辆控制单屏验收

横屏左侧为动力与点动，右侧为车辆功能。竖屏将车辆功能排在动力区下方。「详情」在车辆功能区显示完整设备 ID、错误、采样时间和灯态，内容可独立滚动。展开详情、切换驾驶方或刷新回读时，检查「停车并锁定」始终在动力区底部。[车辆控制图标 SVG 源文件](docs/vehicle-control-icons.svg)

- 离线样例与独立直连模式在顶部显示目标车、数据来源、最近命令、命令回执和属性回读。方向键中心的普通「停车」将输出归零，保留解锁状态。
- 受控实车台架在顶部显示驾驶方和下一步操作。现场驾驶员登录后，点「开始现场驾驶」取得控制权，确认动力锁定，再按需点「解锁动力」。方向键点击后发送无时长的锁存速度，直到点击「停车」发送零速。切换方向只在速度或转向发生变化时发送新命令，页面离开、失联和安全联锁会停车。「停车并锁定」通过孪生网关停车并撤销驾驶权。车辆功能的回执在功能区上方，轮速输出与动力状态看「现场点动」。
- 大屏申请接管时核对申请人，现场点「拒绝」或「停车并同意接管」。确认上方变为「大屏正在控制」且动力锁定。调度交还或现场「收回并停车」后，应显示无人控制、动力锁定、左右轮为零。失联时先核对现场，再点「重新读取车况」。

| 验收环境 | 操作和记录 |
| --- | --- |
| Android 本地构建 | 运行 `gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`。 |
| 模拟器 / 离线样例 | 横竖屏检查 17 个按钮在首屏可见，触控区域至少 48 dp。上下拖动控制页，再开合详情，核对两个停车按钮的位置。验证普通停车将输出归零且保持解锁，停车并锁定将输出归零并锁定动力。逐个测试氛围灯、装卸、告警、蜂鸣器和策略入口。 |
| 模拟器 / 本地假网关 | 注入等待回执、拒绝、超时、缺少新采样和属性不一致。核对固定状态栏分别显示回执和属性读数，详情能查完整错误。氛围灯收到确认后，核对晚于命令和前次采样的 `AmbientOn`。 |
| 项目平板 | 记录型号、系统版本、扣除系统栏和应用导航后的 dp、字体缩放。各截一张横屏和竖屏首屏，启用 TalkBack 检查动作、状态和两个停车入口。 |
| 授权台架 | 记录 APK、设备、端口、云端模式、指令、命令回执与实际回读。在约定台架环境复核两种停车和一项外设。实物、串口及云端记录单独附在 PR。 |

Android 16 模拟器离线样例截图。[横屏](docs/issue-76/emulator-controls-landscape.png) · [竖屏](docs/issue-76/emulator-controls-portrait.png)

## 驾驶视觉与视觉模型

「驾驶视觉」页在单引擎 [`YoloOnnxEngine`](app/src/main/java/com/miningtruck/experiment/hmi/vision/YoloOnnxEngine.kt) 上使用 [`UnifiedModelRegistry`](app/src/main/java/com/miningtruck/experiment/hmi/vision/ModelRegistry.kt)。默认基线使用 `helmet3_trained.onnx`、`adas9.onnx`、`dms6_best.onnx`。页面也可切换到第二组模型，使用 `helmet11.onnx`、`road_user11.onnx`、`road_hazard11.onnx` 和 `fatigue_yolo11_baseline_best.onnx`，其中 ADAS 同时合并道路使用者与路面危险两个模型的检测结果。两组模型共用 `320×320` letterbox 灰边 114、`/255`、RGB→CHW、输出 `[1,4+C,N]` 解码与逐类 NMS。模型版本、输入/输出格式和加载状态在右侧持续显示。

| 场景 | 模型资产 | 标签（索引顺序，亦见于模型 `metadata_props.names`） | 阈值 | 判定与事件 |
| --- | --- | --- | --- | --- |
| `HELMET` | `assets/helmet11.onnx`（默认）或 `assets/helmet3_trained.onnx` | `helmet, head, person` | conf 0.30 / IoU 0.45 | 单人安检连续三帧疑似未戴→ `NO_HELMET`，固定 `CRITICAL` |
| `ADAS` | `assets/adas9.onnx` | `pedestrian, pothole, vehicle, animal, speed_breaker, left_hand_curve, right_hand_curve, bridge_ahead, name_board` | conf 0.30 / IoU 0.45 | 框高法 `d=0.8×图宽×H/框高`（H：行人 1.65 / 车 1.5 / 动物 0.6 m；框高 ≤0.04×图宽跳过）；`<5 m` `CRITICAL`、`<10 m` `HIGH`、10–20 m 且框底在下 1/3 时 `HIGH`；无距离类别按风险基数（`[3,2,2,3,1,1,1,1,0]` + 下 1/3 加权）定级 → `ADAS_COLLISION_RISK` `HIGH`/`CRITICAL` |
| `DMS` | `assets/dms6_best.onnx` | `Open Eye, Closed Eye, Cigarette, Phone, Seatbelt` | conf 0.35 / IoU 0.45 | `Phone` `CRITICAL`；`Closed Eye`/`Cigarette` `HIGH`；有眼部框但未见 `Seatbelt` `HIGH` → `DMS_DRIVER_ALERT` |

- **防抖冷却**。`VisionDebouncer` 按契约第 9 节确认连续命中（HELMET 3 帧、ADAS 5 帧、DMS 5 帧）。`occurred_at` 取第一帧。冷却期（3000、5000、4000 ms）内重复检出计入 `suppressed_count`。事件使用 UUID v4。确认帧立即更新画面、横幅、蜂鸣和震动。孪生事件由独立 FIFO 队列异步上报，等待队列最多 16 条。队列已满、配置已变更、服务未配置或请求失败时，界面显示对应结果。离开视觉页后，当前配置下已经排队的事件继续上报。更改配置时，旧配置下尚未发送的事件失效，已发送请求的迟到回执不更新新配置的状态。
- **检测能力与统一模型**。ADAS、DMS、HELMET 是独立能力开关，可同时启用；界面不再提供 YOLOv8/YOLO11 手动切换，统一使用 `UnifiedModelRegistry.production` 描述的 baseline ONNX 格式（320×320、RGB/CHW、/255、[1,4+C,N]、class-wise NMS）。模型状态显示 loading/ready/error 和具体错误；旧 YOLO11 双模型路由不作为用户可选生产路径。
- **检测框标注**。CameraX、测试图和孪生画面统一在每个检测框旁显示原始模型类别名与置信度百分比，例如 `pedestrian 87%`、`Phone 91%`。置信度按 0..100% 四舍五入，标签优先放在框上方并在靠边时自动调整到框下方/框内，多个标签尽量避免重叠；红色告警框的文字保持可读。
- **前后摄坐标**。分析帧保持未镜像，前摄只在显示层对检测框和标签做水平镜像，后摄、样本和孪生帧保持原方向；前后摄切换、横竖屏变化时应使用同一投影坐标。
- **2×2 画面来源**。`SourceSelection.kt` 定义现实/孪生（`scene_mode`）与前摄/后摄（`camera_facing`）两个独立维度：现实模式绑定显式选择的平板相机朝向，不做场景绑定或另一镜头回退；孪生模式使用 `VirtualDualFrameSource` 的 CAB（前摄）或 ROAD（后摄）车道，只消费所选车道，超过 2 秒无帧标记断开，恢复后开启新流并清空旧队列。测试图回放是显式入口，不作为静默回退。心跳和 `DetectionEvent` 的 `frame_source` 取实际帧来源：`sample`、`camera` 或 `twin`；离页、后台暂停、相机启动失败或相机超过 1 秒无帧时 `frame_source` 为 `null`，但 `scene_mode`/`camera_facing` 仍保留当前 2×2 选择。`scene_mode` 与 `camera_facing` 为可选字段，旧客户端不发送时服务端按 `null` 保存。拒绝相机权限时现实模式显示具体原因且不切换到样本回放。更换帧源、镜头、模式或从中断恢复时重新累计连续帧和冷却。
- **模型资产打包**：原有三份模型约 36 MB，从本机被忽略目录 `local/__原版_newappcom/app/src/main/assets/` 复制入 `assets/`；`app/build.gradle.kts` 的 `androidResources { noCompress += listOf("onnx") }` 保证 APK 内以 STORED 方式存储。可用 `unzip -lv app-debug.apk | grep onnx` 或 Python `zipfile` 检查 `compress_type == 0`。模型依赖 `com.microsoft.onnxruntime:onnxruntime-android:1.14.0`（与旧工程一致，在本地 Gradle 缓存中）；升级版本时需重新验证真机推理。
- **内置样本图**。`assets/samples/synthetic_*.jpg` 为此项目使用 Pillow 的基本形状、线条与色块原创绘制的 640×480 合成插画，人物为虚构形象。素材随项目分发，另有 13 张第二组合成 PNG 用于车外回放。三种模式均把图像像素交给 APK 内的 ONNX Runtime 实际推理。默认首图用于演示近距行人、闭眼或裸头。其余图可用于切换检查，插画中的每种目标未必都会被模型检出。

**历史 API 31 模拟器回放（#7，不是 #10 真机验证）**。模拟器禁用前后相机，访问回环 `mock` 服务。三种首图均在画面中产生检测框和告警，并收到服务器回执。ADAS 检出 `pedestrian`，约 3.8 m，`CRITICAL`。DMS 检出 `Closed Eye`，`HIGH`。HELMET 检出 `head`，`CRITICAL`。模拟派车后，ADAS 将任务从 `TO_LOAD` 置为 `SAFETY_HOLD`，车机收到更新。选相机时界面提示无可用摄像头，心跳发 `null`，离开视觉页后仍为 `null`。

**已验证范围**。JVM 单测覆盖预处理、解码、NMS、三场景规则、两组模型注册、帧源切换与过期恢复、防抖冷却、慢上报、本地假 HTTP 与事件报文。APK 校验七份 ONNX 均以 `ZIP_STORED` 存储。合成样本只用于检查演示链路。真机 CameraX、真机蜂鸣和震动、模型现场精度及实车 `SAFETY_HOLD` 仍需现场验收。`adas9`、`dms6_best` 与第二组模型暂未完成现场精度对比。

## 孪生服务联动

配置 `TWIN_SERVER_URL` 与 `TRUCK_ID` 后，车机通过 `TwinClient` 以 HTTP 调用孪生服务：

- 启动时 `GET /api/v1/health` 显示服务运行模式（`mock` / `live`）；
- 每 5 秒 `POST /api/v1/trucks/{truck_id}/heartbeat`，上报当前场景、画面模式、摄像头朝向与帧来源，并把响应里的当前任务显示在「车况总览 → 当前调度任务」；
- 视觉流水线通过 `VehicleCloudViewModel.submitDetectionEvent` 调用 `POST /api/v1/trucks/{truck_id}/events` 上报 `DetectionEvent`（见[契约 6.5 与 9](../../docs/smartmine-contract.md#65-ai-检测事件上报-post-apiv1truckstruck_idevents)），成功后刷新心跳与任务横幅。

车机不做孪生服务鉴权（服务仅在本机或可信局域网使用），`TWIN_SERVER_URL` 未填时只显示「未配置孪生服务」。`Application` 已允许明文 HTTP 以便连接局域网孪生服务，真实云访问仍走 HTTPS。

## 代码入口

- [MainActivity.kt](app/src/main/java/com/miningtruck/experiment/hmi/MainActivity.kt) 启动 Compose 并应用车机主题。
- [VehicleDashboard.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleDashboard.kt) 定义四个 Tab 和面板，用 `rememberSaveable` 保存当前页面；「驾驶视觉」包含 2×2 画面源控件、场景/模型配置、检测框叠加、告警横幅与相机权限流程。
- [VisionController.kt](app/src/main/java/com/miningtruck/experiment/hmi/VisionController.kt) 编排视觉页：管理 2×2 画面源、样本/孪生帧与预览、加载 ONNX 会话、后台推理循环、告警横幅、本地声光提示与事件上报。
- `vision/` 包：[YoloOnnxEngine.kt](app/src/main/java/com/miningtruck/experiment/hmi/vision/YoloOnnxEngine.kt)（预处理/解码/NMS）、[VisionScenario.kt](app/src/main/java/com/miningtruck/experiment/hmi/vision/VisionScenario.kt)（三场景规则与测距）、[VisionDebouncer.kt](app/src/main/java/com/miningtruck/experiment/hmi/vision/VisionDebouncer.kt)（防抖冷却）、[FrameSource.kt](app/src/main/java/com/miningtruck/experiment/hmi/vision/FrameSource.kt)（样本/相机/孪生双路帧）、[SourceSelection.kt](app/src/main/java/com/miningtruck/experiment/hmi/vision/SourceSelection.kt)（2×2 选择与识别配置状态）、[VisionPipeline.kt](app/src/main/java/com/miningtruck/experiment/hmi/vision/VisionPipeline.kt)（本地推理结果与事件构造）、[OnnxYoloSession.kt](app/src/main/java/com/miningtruck/experiment/hmi/vision/OnnxYoloSession.kt)（ONNX Runtime 适配）、[CameraXSupport.kt](app/src/main/java/com/miningtruck/experiment/hmi/vision/CameraXSupport.kt)（CameraX 绑定与旋转）、[AndroidVisionSupport.kt](app/src/main/java/com/miningtruck/experiment/hmi/vision/AndroidVisionSupport.kt)（资产加载、RGBA 解析、声光提示）。
- [VehicleCloudViewModel.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleCloudViewModel.kt) 处理配置导入与持久化、影子读取、车辆命令回执、样例模拟、心跳与事件上报。
- [VehicleConfig.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleConfig.kt) 定义 `VehicleConfig`、`KeyValueStore`、`VehicleConfigStore` 和属性文件校验。
- [PrefsKeyValueStore.kt](app/src/main/java/com/miningtruck/experiment/hmi/PrefsKeyValueStore.kt) 用 `SharedPreferences` 实现 `KeyValueStore`。
- [VehicleGateway.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleGateway.kt) 定义 `VehicleGateway` 抽象与结果类型；[IotdaVehicleGateway.kt](app/src/main/java/com/miningtruck/experiment/hmi/IotdaVehicleGateway.kt) 通过官方 SDK 查询影子和下发命令。
- [ShadowParser.kt](app/src/main/java/com/miningtruck/experiment/hmi/ShadowParser.kt) 解析 `SmartCockpit` 基础车况和可选蜂鸣器状态。
- [VehicleCommand.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleCommand.kt) 定义车辆命令的参数校验、契约报文与回执判定。
- [TwinClient.kt](app/src/main/java/com/miningtruck/experiment/hmi/TwinClient.kt) 调用孪生服务的 `health`、心跳和 `DetectionEvent` 接口。
- [SampleVehicle.kt](app/src/main/java/com/miningtruck/experiment/hmi/SampleVehicle.kt) 是离线样例模式下实现 `VehicleGateway` 的本地模拟；[VehicleSamples.kt](app/src/main/java/com/miningtruck/experiment/hmi/VehicleSamples.kt) 定义两条样例读数。
- [strings.xml](app/src/main/res/values/strings.xml) 保存 UTF-8 界面文字和单位格式。
