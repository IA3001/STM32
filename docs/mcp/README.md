# MCP 共享包

本目录提供各小组复用的 MCP 接入说明、空配置模板和一个脱敏的华为云 IoTDA MCP 服务端示例。

## 包含内容

- `serial-mcp-setup.md` 说明上游项目、安装方式、发现、打开、读写和日志采集流程
- `serial-mcp-config.example.json` 串口参数模板
- `huawei-iotda-mcp-setup.md` 华为云 IoTDA MCP 的安装、配置和只读验证流程
- `huawei-iotda-mcp-config.example.json` IoTDA 配置模板
- `../../tools/mcp/huawei_iotda_server.py` 可复用的 IoTDA API MCP 服务端
- `../../tools/mcp/requirements.txt` 服务端依赖

## 安全边界

- 仓库只保存模板、启动说明和示例代码
- 真实 IAM Token、密码、设备密钥、应用临时凭据只放在本机
- 不提交 `*.local.*`、`.env`、Token 文件、Flash 备份和真实设备日志
- IoTDA MCP 默认只做查询。下发命令、修改物模型或操作设备前，必须由用户明确提出
- 串口验证优先使用 `list_ports`、`open`、`read` 和 `get_log`。写入、复位、烧录属于实际设备操作，需要单独记录

## 其他小组的最短接入路径

1. 复制本目录的两个 `*.example.json` 为本机配置文件
2. 填写自己的串口号、波特率、IoTDA endpoint、project、instance 和设备标识
3. 安装 `tools/mcp/requirements.txt` 中的依赖
4. 启动 IoTDA MCP，并用 `list_apis` 或 `get_api` 做只读检查
5. 用串口 MCP 列出端口并读取启动日志
6. 将实际设备、云端、平板和仿真结果写入对应 Issue 或 PR

## 部署演示的验收顺序

```text
本地契约检查
  -> STM32 宿主测试
  -> Android 构建与单测
  -> Vue 测试与构建
  -> 孪生服务测试
  -> 启动 Mock 孪生服务和大屏
  -> 串口 MCP 读取设备日志
  -> IoTDA MCP 只读查询设备影子
  -> 如需控制，再执行用户明确授权的单个命令并记录回读
```

此目录不替代真实硬件验收，也不把 CI 变成必须连接硬件的流水线。
