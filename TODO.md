# 三组工程标准化改造计划

每个小组都有自己的实车和平板。三组拿同一套 STM32、Android 和 Vue 交付版本，填写本组的网络、华为云 IoTDA 和设备配置，就能独立部署整套系统。三组共用物模型、接口约定、空配置模板和验收用例。

## 1. 拉取后核对现有实现

- [x] 拉取 `2-HMI` 和 `3-Vue` 的上游代码，记录基线和运行入口。
- [x] 确认三个工程的配置入口，以及实际部署依赖的服务。
- [x] Android 和大屏实现第三方接入前，先查官方 SDK 和现成库，核对运行环境、认证方式和所需接口。本轮 Android 用 OkHttp 和 Gson 接入 IoTDA Token API，大屏复用官方 Python IoTDA SDK 和 python-dotenv。
- [ ] 通过 fork + PR 向两组提交本地改动并由对方审阅。

STM32 的配置外置已实现，尚未提交。第二组从上游 `49a1356` 建立本地分支 `codex/iotda-hmi-mvp`。该基线包含 Flask 模拟服务和两个 ONNX 模型。本轮将曾保存在主工作区的 `com.mine.hmi` 车机迁入该仓库，升级到 JDK 17 构建并移植 IoTDA 配置和灯控。第三组从上游 `b281c13` 建立本地分支 `codex/iotda-dashboard-mvp`，沿用原 Vue 3D 调度仿真与 Python 入口。

## 2. 固定接口和分工

- [ ] 第一组的 **STM32** 通过 IoTDA 设备侧 MQTT 上报车况，接收约定的命令并回报执行后的实际状态。
- [x] 第二组的 **Android 车机 MVP** 直接调用华为云 IoTDA 应用侧 HTTPS API。交付 Android 车机和 YOLO 训练产物。各组用自己的平板和 STM32 实车验收，早期 Flask 和 MQTT 模拟器仅作为开发记录。
- [x] 第三组的 **Vue** 保留 3D 展示与调度仿真。Python 服务调用华为云 IoTDA 应用侧 HTTPS API，页面通过同源接口读车况和执行灯控。
- [ ] 对齐 `SmartCockpit` 物模型的字段、类型、单位和采样时间。首轮核对 `Temp`、`Humi`、`Lumi`、`carSpd`、`btrNum`、`egnSt`、`lampSt`。灯控命令为 `SmartCockpit.Light`，参数 `Light` 取 `ON` 或 `OFF`，用新上报的 `lampSt` 核验结果。
- [ ] 每组核对自己的设备映射。固件上报、Android 查询和 Vue 查询使用同一个完整 `device_id`。车号用于展示和验收记录。

## 3. 配置外置

### STM32

本轮固件工作只涉及部署和验收。各组用已经外置的配置构建并验证现有 MQTT、命令解析和 CAN 链路。

- [x] 仓库提供 `USER/deployment_config.example.h`，部署参数留空，MQTT 端口沿用默认 `1883`。实际参数填入被 Git 忽略的 `USER/deployment_config.local.h`。
- [x] 通过本机头文件给 Keil 提供热点名称和密码、MQTT 主机和端口、完整设备 ID、Client ID 和 MQTT 密码。设备 ID 同时用于 MQTT Username 和主题。换配置后重新编译、烧录。
- [ ] 各组用本组配置编译并烧录，在实车上验证 MQTT 上报。

### Android

- [x] 仓库提供空的 `deployment.example.properties`。开发机可复制成被 Git 忽略的 `deployment.local.properties`，Gradle 从中读取非敏感的构建默认值。
- [x] 平板设置页支持填写 IoTDA 应用侧 HTTPS 地址、项目 ID、按需填写的实例 ID、完整设备 ID。设置页的值优先，同一个空默认值 APK 可供三组部署。IAM Token 在联调运行时单独提供。
- [x] 车机使用当前配置读本组设备影子、下发灯控并显示回读状态。请求合约测试使用两套独立配置。
- [x] 继承原 `com.mine.hmi` 的 CameraX、内置 ONNX 安全帽模型和自检样图。第二组提供的模型独立保留。
- [x] 用 JDK 17 构建并通过 8 项单测和 lint。Android 12 模拟器运行戴帽、无帽两张 ONNX 自检样图和 CameraX 虚拟摄像头推理，验证重启后仍保存本组设备和实例 ID，IAM Token 随进程退出清除。
- [x] 在目标平板安装车机 1.2.0，验证后置摄像头实时取流、ONNX 推理与检测结果上报。真实场景的识别准确率留待各组实车验收。
- [x] 对接第三组现行调度接口。各组在车机填写本组大屏地址和大屏车辆编号，车机按运单、车辆与检查轮次发送检测样本和发车确认。用 USB 连接目标平板与本机大屏服务，验证摄像头回报、通道占用时禁用发车按钮以及通道清空后的仿真发车。

### Vue

- [x] 在 `3-Vue` 的 `start.py` 同级提供空的 `.env.example`，将实际 `.env` 加入 `.gitignore`。各组复制模板、填写本组配置，再用现有启动入口运行。

  ```dotenv
  IOTDA_APP_ENDPOINT=
  IOTDA_PROJECT_ID=
  IOTDA_INSTANCE_ID=
  IOTDA_DEVICE_ID=
  IOTDA_IAM_TOKEN=
  ```

- [x] Python 服务启动时显式加载 `.env`，用本组配置查询设备影子、下发灯控。IAM Token 留在服务端。Vue 使用同源接口获取车况和操作结果，换车或换 Token 后修改 `.env` 并重启服务。八项调度测试与两套配置的 SDK 请求合约测试通过。
- [x] 在 Edge 用模拟车况验证空配置仿真、设备 ID 与车况显示、鉴权失败恢复、新回读确认、旧回读超时、跨来源灯控拒绝。

## 4. 每组独立验收

- [ ] 三个仓库分别交付可部署版本、配置模板和启动说明。每组用自己的热点、IoTDA 配置、实车和平板，从模板开始配置。
- [ ] 本组实车连续上报两帧，Android 与 Vue 都读到同一设备及两次采样结果。
- [ ] 在真实 IoTDA 实例检查固件上报后设备影子的 `reported.event_time` 是否有效且会更新。两端用它区分旧回读和新回读。[华为云 MQTT 属性上报文档](https://support.huaweicloud.com/api-iothub/iot_06_v5_3010.html)说明，缺失或格式错误的上报时间以平台时间为准。
- [ ] Android 开灯、Vue 关灯。每次都核对实体车灯、新的 `lampSt` 和两端显示，记录组号、车号和三个仓库的版本。
