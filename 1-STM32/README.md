# 1-STM32

## 配置本组实车

从仓库根目录执行：

```powershell
Copy-Item USER/deployment_config.example.h USER/deployment_config.local.h
```

已有本机配置时，直接编辑原文件。填写本组热点名称和密码、IoTDA 设备侧 MQTT 主机和端口、完整设备 ID、对应的 MQTT Client ID 和 Password。配置值使用 C 字符串字面量，双引号写作 `\"`，反斜杠写作 `\\`。IoTDA 的 MQTT Username 和主题都由完整设备 ID 生成。

打开 `USER/HZ.uvprojx`，用 Keil 重新编译并下载。每次换热点或设备凭据都要重新编译和烧录。模板里的端口沿用当前 TCP MQTT 链路，使用与板端现有连接方式匹配的设备接入地址。

提交 `deployment_config.example.h` 作为模板，真实配置留在 Git 忽略的 `deployment_config.local.h`。固件编译产物也包含这些值，提供给其他组时请共享源码及模板，让各组自行构建。
