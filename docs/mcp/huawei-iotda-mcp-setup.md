# 华为云 IoTDA MCP 接入说明

仓库提供 `tools/mcp/huawei_iotda_server.py` 作为可复用的脱敏服务端示例。它使用华为云 IoTDA Python SDK 动态发现 API，并暴露三个工具。

- `list_apis` 搜索 API 名称、中文摘要和分组
- `get_api` 查看请求字段、类型和路径
- `call_api` 调用 API。查询可以直接使用，修改物模型、下发设备命令等写操作必须得到用户明确要求

## 安装

在仓库根目录执行：

```powershell
python -m venv .venv-mcp
.\.venv-mcp\Scripts\python.exe -m pip install -r tools/mcp/requirements.txt
```

## 本机配置

复制 `huawei-iotda-mcp-config.example.json` 到本机安全目录，并把 `token_file` 指向只允许当前用户读取的文件。Token 文件只放 `X-Auth-Token` 的值，不要提交 Git。

也可以使用环境变量：

```powershell
$env:IOTDA_APP_ENDPOINT = "https://<application-endpoint>.myhuaweicloud.com"
$env:IOTDA_PROJECT_ID = "<project-id>"
$env:IOTDA_INSTANCE_ID = "<instance-id>"
$env:IOTDA_TOKEN_FILE = "C:\Users\<user>\.config\smartmine\iotda-token.txt"
$env:IOTDA_PRODUCT_ID = "<product-id>"
.\.venv-mcp\Scripts\python.exe tools/mcp/huawei_iotda_server.py
```

配置文件方式：

```powershell
$env:IOTDA_MCP_CONFIG = "C:\Users\<user>\.config\smartmine\huawei-iotda.json"
.\.venv-mcp\Scripts\python.exe tools/mcp/huawei_iotda_server.py
```

服务端使用标准 MCP stdio 传输。不同 AI 客户端的 MCP 注册字段略有差异，统一指向上面的 Python 命令即可。

## 只读检查

首次接入只做以下检查：

1. `list_apis(search="device", limit=10)`
2. `get_api(api="ShowDeviceShadow")` 或以 `list_apis` 返回的实际名称为准
3. `call_api` 查询产品、设备或影子
4. 记录 HTTP 状态码、实例、设备和时间

不要把返回体中的 Token、密钥、手机号或完整设备隐私数据写入仓库日志。需要提交时只保留脱敏后的字段和结果摘要。

## 与本项目的关系

Android、Vue 和孪生服务继续使用各自的 `*.example` 配置。MCP 只作为开发、诊断和验收辅助工具，不把凭据硬编码进应用，也不绕过现有服务的鉴权。
