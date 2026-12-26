# 智慧矿卡实验分支

从空工程重写固件、车机和大屏。根据实板引脚、设备协议和三端联调需求建立新代码，各组继续使用自己的实车、平板、网络和 IoTDA 配置独立部署。

## 从第一段代码开始

1. [运行 Vue 大屏](3-Vue/README.md)，点击「切换样例」，观察同一辆车的时间和读数变化。新建源码、配置与文档统一用 UTF-8，编辑器通过 `.editorconfig` 识别编码。
2. STM32 用 CubeMX 为 STM32F103ZE 生成 HAL 初始化代码。按实板核对时钟和串口引脚，把业务逻辑放进独立的 `.cpp` 文件。先在串口输出一条固定读数，再读取真实传感器，最后接入 ESP8266 和 MQTT。串口的显示编码与固件输出保持一致。
3. Android Studio 用 Empty Activity 创建 Kotlin 工程，先用 Compose 显示相同样例，然后在目标平板验证 IoTDA 查询。Web 和 Android 各自把接口响应转换成显示层所需的数据。样例字段是本实验的页面数据结构，IoTDA 物模型字段在接云时映射。

| 模块 | 技术选型 | 首轮验证 |
| --- | --- | --- |
| `1-STM32/` | STM32F103ZE，C++ 编写应用逻辑，复用 STM32CubeF1 的 HAL 和 CMSIS | 先用 HAL 验证串口及传感器，再通过现有 ESP8266 上报温湿度。候选 MQTT 方案需实测连接、重连、Flash 和 RAM 占用 |
| `2-HMI/` | Kotlin Android 应用，评估华为云 IoTDA 应用侧 Java SDK | 在目标平板构建和运行最小工程，验证鉴权及设备影子查询。若 SDK 或鉴权方式与部署不匹配，保留 Kotlin，通过 OkHttp 调用 IoTDA HTTPS API |
| `3-Vue/` | Vue 3、TypeScript、Vite，用官方 `create-vue` 初始化 | 先用样例数据完成车况显示，再通过服务端接口读取设备影子。IoTDA 凭据由服务端读取 |

## SDK 验证

- **设备端。** 华为云将 IoT Device SDK Tiny 列为资源受限设备的 C SDK，文档列出的主频要求为高于 100 MHz。STM32F103ZE 的主频为 72 MHz，先评估精简配置、ESP8266 传输适配、MQTT/TLS 和资源占用，再决定是否采用。也可验证现有模组固件提供的 MQTT 能力，或接入适合该传输方式的轻量 MQTT 库。[华为云设备侧 SDK](https://support.huaweicloud.com/intl/en-us/sdkreference-iothub/iot_02_0178.html) · [STM32F103ZE](https://www.st.com/en/microcontrollers-microprocessors/stm32f103ze.html) · [STM32CubeF1](https://www.st.com/resource/en/user_manual/um1847-getting-started-with-stm32cubef1-firmware-package-for-stm32f1-series-stmicroelectronics.pdf)
- **车载端。** Kotlin 可调用 Java 库。华为云应用侧 Java SDK 文档给出 JDK 8+ 与 AK/SK 示例。实际采用前验证目标 Android 平板上的依赖、运行和鉴权，长期云密钥留在服务端或受控环境。华为云同名 Android SDK 属于设备侧，车机查询设备影子时优先评估应用侧接口。[Kotlin 与 Java 互操作](https://kotlinlang.org/docs/java-interop.html) · [华为云应用侧 Java SDK](https://support.huaweicloud.com/intl/zh-cn/sdkreference-iothub/iot_10_10002.html) · [华为云应用侧 API](https://support.huaweicloud.com/intl/zh-cn/devg-iothub/iot_02_9981.html)
- **大屏端。** 使用 `vue-tsc` 做类型检查，通过 Vite 构建。[Vue TypeScript 指南](https://vuejs.org/guide/typescript/overview)

## 首轮联调

1. 新建本组测试设备，确定温湿度的字段、单位和采样时间。仓库提交空配置模板，实际 Wi-Fi、设备和云端配置由各组本地提供。
2. 让新固件通过 MQTT 上报两次温湿度。Android 和大屏都读到同一个设备 ID，以及这两次更新的采样时间和数值。
3. 记录实板、模组固件、平板系统、依赖版本和结果，再决定是否扩展到命令下发与状态回读。
