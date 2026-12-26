# 华为云 IoTDA 控制台取值指南

每组用自己的云资源、战舰板和平板。第一次部署，先开通本组的 IoTDA 实例，再在实例里建产品、定义氛围灯命令、注册板子。已有设备时可直接看[配置速查](#配置速查)。同一辆车在固件和车机里使用同一个完整设备 ID。

## 从零开通实例和创建产品

### 输入密码时记下对应的账号

| 在哪一步输入或拿到 | 当场记录什么 | 下次在哪里用 |
| --- | --- | --- |
| 登录华为云控制台 | 创建资源用的华为云账号名、登录方式、账号负责人。由负责人保管该登录方式对应的密码。 | 找回本组实例、调整产品和管理 IAM 用户。 |
| 创建或领取车机用的 IAM 用户 | **所属华为云账号名 + IAM 用户名 + 该 IAM 用户自己的密码**。如果首次登录要求改密码，保存改后的密码。 | 获取 IAM 用户 Token 的 `domain.name`、`user.name` 和 `user.password` 三项。 |
| IoTDA 注册板子并选择「密钥」认证 | 本板的完整设备 ID 和注册成功时显示的设备密钥，连同实例名记成一条。 | 在这块板子的设备详情取 MQTT 连接参数。 |
| 配置手机热点 | 热点名和该热点的 Wi-Fi 密码。 | STM32 的 `DEPLOY_WIFI_SSID`、`DEPLOY_WIFI_PASSWORD`。 |

每组建一条本机部署记录，将**所属账号、区域、IAM 项目 ID、实例名和 ID、资源空间、产品名和 ID、板子的完整设备 ID**放在一起。密码和密钥用组内授权的密码管理器保存，用同样的账号名或设备 ID 标注。共享文档和群里只写由谁保管、到哪里找。

### 开通本组的 IoTDA 实例

1. 用本组账号登录华为云控制台。先在顶部选本组区域，再从服务搜索进入「设备接入 IoTDA → IoTDA 实例」。实例列表按当前区域显示。
2. 首次访问若看到「开通设备接入服务」，先按页面开通，再回实例列表看是否已有标准版免费单元 `S0`。若仍没有本组实例，点「购买实例」，在「标准版」中查可用规格。控制台提供 `S0` 时，可用于课程台架。需要命名时填写便于辨认的实例名，例如 `group-02-iotda`。提交前在确认页核对区域、规格和费用。页面只有付费规格时，由本组负责人确认后再提交。
3. 回「IoTDA 实例」列表，打开刚建实例的「详情」，记下实例 ID。点实例卡片的名称进入实例，确认左侧出现「产品」和「设备」。进「总览 → 接入信息」，核对实例提供的应用侧 HTTPS 和设备侧接入方式，特别是实验固件需要的普通 MQTT/TCP。 [两类接入地址怎么取](#找区域实例和接入地址)

### 配产品并注册设备

1. **先建产品。** 在本组实例内点「产品 → 创建产品」。资源空间选本组空间，首次部署可用该实例的默认空间。有自定义选项时，设备类型和产品名可用本组名称，例如 `MiningTruck` 和 `group-02-mining-truck`。协议选 `MQTT`、数据格式选 `JSON`。创建后打开产品详情，记下**产品 ID 和所属资源空间**。这里定义的是一类车可以上报什么、接收什么命令。
2. **再配物模型。** 在产品详情找「模型定义」或「基本信息 → 自定义模型」。点「添加服务」，服务 ID 填 `SmartCockpit`，已有同名服务时直接打开。点「新增命令」，命令名填 `AmbientStrip`。在「新增下发参数」和「新增响应参数」两处都添加布尔型 `on`。保存后重开命令，核对服务 ID、命令名和两个参数，字母大小写与固件、车机保持一致。 [氛围灯接口、请求和回执](ambient-strip.md)
3. **注册本组板子。** 点「设备 → 所有设备 → 注册设备」。选刚才的资源空间和产品，填写该板的设备标识码（例如 `truck-02-board-01`）和便于辨认的设备名称，认证类型选「密钥」。提交成功后保存完整设备 ID 和设备密钥。注册时输入的标识码是 `node_id`，STM32 和 Android 配置用平台返回的完整 `device_id`。
4. **取 MQTT 参数。** 在该设备详情点「MQTT 连接参数 → 查看」。若页面要求输入设备密钥，使用这块板注册时的密钥。把显示的 `clientId` 和 `password` 成对填入固件。本固件以完整设备 ID 作为 `username`，应和页面显示的一致。密钥遗失时，先和本组确认受影响的设备，再从设备详情找重置密钥入口，更新连接参数。 [固件配置与烧录](../1-STM32/README.md#配置-iotda)

现在可以回到设备详情核对所属产品和完整设备 ID，再去查本组 [IAM 项目 ID](#找-iam-项目-id)、取[车机临时凭据](#获取车机-iam-临时凭据)。

## 配置速查

| 要找的值 | 去哪里找 | 写到哪里 |
| --- | --- | --- |
| 区域代码，例如 `cn-north-4` | 控制台顶部选择区域，再到「我的凭证 → API 凭证」核对对应项目 | Android `IOTDA_REGION` |
| IoTDA 实例 ID | 「设备接入 IoTDA → IoTDA 实例 → 本组实例的详情」 | Android `IOTDA_INSTANCE_ID`，实例要求指定路由时填写 |
| 应用侧 HTTPS 地址 | 进入本组实例 →「总览 → 接入信息 → 应用接入」，找 HTTPS | Android `IOTDA_APP_ENDPOINT` |
| 设备侧 MQTT 地址和端口 | 同一实例 →「总览 → 接入信息 → 设备接入」，找普通 MQTT/TCP | STM32 `DEPLOY_MQTT_HOST`、`DEPLOY_MQTT_PORT` |
| IAM 项目 ID | 顶部用户名 →「我的凭证 → API 凭证」→ 与 IoTDA 同区域的「项目 ID」 | Android `IOTDA_PROJECT_ID` 和 IAM Token 请求的 `scope.project.id` |
| 资源空间、产品 ID | 实例内「产品 → 本组产品」，在基本信息查看 | 注册设备时选相同资源空间和产品，更新物模型时按产品 ID 定位 |
| 完整设备 ID | 实例内「设备 → 所有设备 → 本组设备的详情」 | STM32 `DEPLOY_IOTDA_DEVICE_ID` 和 Android `IOTDA_DEVICE_ID` |
| MQTT Client ID、连接密码 | 「设备详情 → MQTT 连接参数 → 查看」 | STM32 `DEPLOY_MQTT_CLIENT_ID`、`DEPLOY_MQTT_PASSWORD` |
| 临时 AK、SK、Security Token | IAM 获取用户 Token，再调用 `CreateTemporaryAccessKeyByToken` | Android `IOTDA_TEMP_AK`、`IOTDA_TEMP_SK`、`IOTDA_SECURITY_TOKEN` |
| 华为云账号名、IAM 用户名和密码 | 本组账号持有人或 IAM 管理员提供 | 网页登录和 IAM 用户 Token 请求 |
| 热点名称和密码 | 本组 2.4 GHz 手机热点设置 | STM32 `DEPLOY_WIFI_SSID`、`DEPLOY_WIFI_PASSWORD` |
| ROMA MCP 订阅 Key、Secret | ROMA Exchange 的 `IOTDA` 资产 →「订阅信息」 | 该资产的 MCP 客户端配置，按「MCP 资产」「部署信息」指定的方式填写 |

固件实际填写 `1-STM32/include/deployment_config.local.h`，车机实际填写 `2-HMI/android/deployment.local.properties`。先从各自的模板复制。已有本地配置时直接编辑原文件。真实值留在本机或设备，记录联调过程时把截图里的凭据遮掉。Vue 当前的 `.env.local` 用来配开发端口和 CAN 台架地址，真实车况接入后将 IoTDA 凭据放在服务端。 [固件模板](../1-STM32/include/deployment_config.example.h) · [车机模板](../2-HMI/android/deployment.example.properties) · [大屏本机配置](../3-Vue/README.md#本机配置)

## 找区域、实例和接入地址

1. 登录华为云，在顶部区域选择器切到本组资源所在区域。在服务搜索框输入「设备接入 IoTDA」，打开控制台。
2. 在「IoTDA 实例」找到本组实例。点「详情」，复制实例 ID。点实例卡片的名称进入实例，左侧会出现「总览」「产品」「设备」等业务菜单。
3. 在「总览」的实例基本信息中点「接入信息」。同一个面板内分别找两种地址。

   | 区块 | 复制什么 |
   | --- | --- |
   | 应用接入 | HTTPS 地址。Android 可填华为云域名或 `https://` 加该域名，保留默认 HTTPS 端口。API 请求路径由 SDK 生成。 |
   | 设备接入 | 普通 MQTT 的主机名和端口。STM32 的主机字段只填域名，端口单独填。若复制到 `mqtt://主机名:1883`，就拆成主机名和 `1883`。 |

实验固件的 ESP8266 当前建立普通 TCP 连接，台架使用过 `1883`。如果本组实例只提供 MQTTS 或要求 TLS，需要先适配固件的 TLS 接入方式。 [固件 IoTDA 配置](../1-STM32/README.md#配置-iotda)

## 找 IAM 项目 ID

1. 点右上角用户名 →「我的凭证」→「API 凭证」。在项目列表找实例所用区域，对照项目名或区域列，复制对应行的「项目 ID」。如果该区域有多个项目，请让本组管理员确认实例所属项目。
2. 记下区域代码和项目 ID。一并填入 Android 的 `IOTDA_REGION` 和 `IOTDA_PROJECT_ID`。获取 IAM Token 时，用这份项目 ID 填 `scope.project.id`。

页面顶部的**账号 ID**标识云账号。**IAM 项目 ID**用于应用请求的项目范围，**IoTDA 实例 ID**用于实例路由，**资源空间**用于在实例中组织产品和设备，**产品 ID**指向物模型，**设备 ID**指向具体板子。按字段名分别复制。

## 获取车机 IAM 临时凭据

在电脑上用 IAM 用户取得 `X-Subject-Token`，再用它换一组给车机的临时凭据。平板导入的是 **临时 AK、临时 SK、Security Token** 和本组连接参数。 [车机导入和到期处理](../2-HMI/android/README.md#平板导入什么为什么有时限)

本组还没有联调用的 IAM 用户时，请账号管理员打开「统一身份认证服务 IAM → 用户 → 创建用户」，选择管理控制台访问并启用密码，安排该用户在本组项目下具备查询设备影子和下发设备命令的权限。若启用了首次登录改密码，先用「IAM 用户登录」完成更改，再用新密码取 Token。控制台管理员可继续负责建实例、改产品等操作。

1. 在 [IAM API Explorer](https://console.huaweicloud.com/apiexplorer/#/openapi/IAM/doc?api=KeystoneCreateUserTokenByPassword) 打开 `KeystoneCreateUserTokenByPassword`。选择本组区域，按下表填写请求。用本组具备设备影子查询和命令下发权限的 IAM 身份。

   | 请求字段 | 填什么 |
   | --- | --- |
   | `auth.identity.methods` | `["password"]` |
   | `auth.identity.password.user.domain.name` | IAM 用户所属的华为云账号名 |
   | `auth.identity.password.user.name` | 本组 IAM 用户名 |
   | `auth.identity.password.user.password` | 该 IAM 用户的密码 |
   | `auth.scope.project.id` | [同区域 IAM 项目 ID](#找-iam-项目-id) |

2. 调用成功后打开**响应头**，复制 `X-Subject-Token`，用它执行 [Android README 的本机 PowerShell 换取步骤](../2-HMI/android/README.md#获取-iam-临时凭据)。脚本请求 `43200` 秒（12 小时），实际到期以响应的 `credential.expires_at` 为准。
3. 从同一次响应复制 `credential.access`、`credential.secret`、`credential.securitytoken`，依次填入 `IOTDA_TEMP_AK`、`IOTDA_TEMP_SK`、`IOTDA_SECURITY_TOKEN`。填写应用侧地址和各项 ID 后保存为 UTF-8（无 BOM），传到平板，打开「设置 → 导入 IoTDA 配置」。 [华为云临时凭据接口](https://support.huaweicloud.com/api-iam/iam_04_0002.html)

STM32 用设备认证参数建立 MQTT 连接，Android 用临时 AK、SK 和 Security Token 调用应用侧 API，ROMA 订阅凭据只送给对应的 MCP 服务。本机 `huawei-iotda` 走 IAM 和 IoTDA API。 [本机 MCP 与 ROMA 订阅](../README.md#查文档和使用-mcp)

## 验收和排查

| 看到的现象 | 下一步去哪查 |
| --- | --- |
| 找不到实例、产品或设备 | 先核对登录账号、区域和实例，再查列表的资源空间筛选和 IAM 权限。产品和设备应在同一资源空间。 |
| 固件没有 `cloud: Wi-Fi connected` | 检查 2.4 GHz 热点、SSID、密码和 ESP8266 串口。 |
| Wi-Fi 已连，固件没有 `cloud: IoTDA online, subscribed` | 在「接入信息 → 设备接入」核对主机和端口。回到设备详情核对设备 ID、Client ID 和连接密码。改本地头文件后重新编译、烧录。 |
| Android 返回 401、403 或 404 | 401 先核对同批次临时凭据和有效期。403 检查 IAM 身份是否有这项操作的权限。404 核对应用侧地址、项目 ID、实例 ID 和完整设备 ID。 |
| Android 查到了影子，但没有温湿度或时间陈旧 | 在「设备详情 → 设备影子」看 `SmartCockpit` 的 `reported` 属性和上报时间。实验固件的温湿度采样与上报待接入，灯控可单独验收。 |
| 下发灯控后车机未确认 | 在「所有设备」确认目标在线，核对串口订阅日志、产品的 `SmartCockpit.AmbientStrip` 和布尔 `on`。依次关灯、开灯，看 `cloud: ambient off`、`cloud: ambient on`、板上灯效和车机「车辆已确认」。 |

网页标签和接口字段可在华为云文档中心复核。已下载离线手册时，可在主工作区的 `docs/dev/` 搜索《设备接入 IoTDA 用户指南》的「购买标准实例」「查看实例」「接入信息」，《设备接入 IoTDA 快速入门》的「创建产品」「注册设备」「MQTT连接参数」，《设备接入 IoTDA API参考》的「获取项目ID」，《统一身份认证服务 IAM 用户指南》的「创建IAM用户」，以及《统一身份认证服务 IAM API参考》的 `CreateTemporaryAccessKeyByToken`。 [华为云文档中心](https://support.huaweicloud.com/)
