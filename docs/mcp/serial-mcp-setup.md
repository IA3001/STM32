# 串口 MCP 接入说明

## 上游项目

本项目当前使用的串口 MCP 是 GitHub 上的 [`qarnet/serial-mcp`](https://github.com/qarnet/serial-mcp)。它提供 `list_ports`、`open`、`read`、`write`、`transact`、`capture_boot`、设备 profile、日志导出和串口资源等能力。仓库 README 中的工具目录与本机运行时的工具名一致。

串口 MCP 由运行环境提供，仓库不复制其服务端二进制。其他小组应直接从上游项目安装或下载对应平台版本，再使用本仓库约定的调用顺序和本机配置格式。

## 推荐调用顺序

1. `list_ports` 查看当前端口、描述和 `profile_matches`
2. 对目标端口调用 `open`。默认使用 115200、8-N-1，必要时显式填写参数
3. 启动后用 `read` 或 `capture_boot` 读取启动日志
4. 请求/响应协议使用 `transact`，单向输出使用 `write`
5. 结束时调用 `get_log` 或 `export_log` 保存证据，再调用 `close`

## 安装参考

Windows 可以从上游项目的 Releases 下载对应的 Windows 可执行文件并放入 PATH，也可以按上游 README 使用 Cargo 安装。安装后先运行 `serial-mcp --help`，再在 AI 客户端中把 MCP 命令指向 `serial-mcp`。

## 配置模板

复制 `serial-mcp-config.example.json` 到本机配置目录，修改 `port`。不要把实际端口配置写进跨组 PR，端口号属于设备现场信息。

```json
{
  "port": "COMx",
  "baudrate": 115200,
  "bytesize": 8,
  "parity": "N",
  "stopbits": 1,
  "flow_control": "none",
  "encoding": "utf-8"
}
```

## 最小软件演示

- 列出端口并记录目标设备的 VID、PID、描述
- 打开端口，不发送控制命令
- 读取 3 至 10 秒启动或周期日志
- 记录端口、波特率、时间、原始日志和是否出现乱码
- 关闭连接

## 真实设备操作

烧录、复位、改变 DTR/RTS、发送控制帧和 CAN 联动都属于实物操作。执行前要在 Issue 或 PR 中写明设备、端口、输入和回读结果。串口 MCP 的日志可以作为证据，不能替代传感器、执行器或实车回读。
