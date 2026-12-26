# 智慧矿卡联合仓库

本仓库包含实车固件、Android 车机和 3D 调度大屏。各组使用自己的实车、平板、网络和华为云 IoTDA 配置，独立部署同一套代码。

```bash
git clone https://github.com/IA3001/STM32.git
cd STM32
```

## 模块入口

| 模块 | 负责内容 | 从哪里开始 |
| --- | --- | --- |
| [1-STM32](1-STM32/README.md) | 第一组负责实车固件、传感器上报和命令执行 | 进入 `1-STM32/`，用 Keil 打开 `USER/HZ.uvprojx` |
| [2-HMI](2-HMI/README.md) | 第二组负责 Android 车机、YOLO 训练与模型 | 进入 [`2-HMI/android/`](2-HMI/android/README.md)，使用 JDK 17 和 Android SDK Platform 35 |
| [3-Vue](3-Vue/README.md) | 第三组负责 Vue 3 + TypeScript 大屏、3D 仿真与调度 | 进入 `3-Vue/`，运行 `npm ci`、`npm run build`，再运行 `python start.py` |

## 各组独立配置

| 模块 | 仓库模板 | 本组配置入口 |
| --- | --- | --- |
| STM32 | [`deployment_config.example.h`](1-STM32/USER/deployment_config.example.h) | 在同目录复制为 `deployment_config.local.h`，填写本组热点和设备侧 MQTT 配置 |
| Android | [`deployment.example.properties`](2-HMI/android/deployment.example.properties) | 在平板「连接设置」填写本组配置，或用 `deployment.local.properties` 提供构建默认值。IAM Token 在平板运行时填写 |
| 大屏 | [`.env.example`](3-Vue/.env.example) | 在同目录复制为 `.env`，由 Python 服务读取。纯仿真可直接启动 |

本组 STM32 经 MQTT 上报车况，Android 和大屏经 IoTDA 应用侧 API 读取同一设备。三端使用同一个完整 IoTDA 设备 ID。平板接入调度时，另填本组大屏的局域网地址和大屏车辆编号。

提交空配置模板，真实凭据留在本机配置或平板。部署步骤和验收方法见各模块说明。

## 协作

用 [GitHub Issues](https://github.com/IA3001/STM32/issues) 跟踪需求、分工和联调结论，用 [Pull Requests](https://github.com/IA3001/STM32/pulls) 审阅改动和验证结果。跨组任务写在同一个 Issue，便于三组查看进度。开发助手从 [AGENTS.md](AGENTS.md) 开始。
