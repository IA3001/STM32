此处放一些 小工具 方便我处理处理一些 收集上来的信息，比如我的转写出来的 docx 需要转化 markdown 格式的文件

## SmartMine 平板配置刷新

`smartmine-config.ps1` 用于本机刷新 Android 车机的 IoTDA 临时凭据，不把凭据提交到仓库：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass `
  -File tools/smartmine-config.ps1
```

脚本会读取平板中已有的非敏感连接配置，交互式输入华为云账号名、IAM 用户名和 IAM 密码，自动获取 `X-Subject-Token`、申请 12 小时临时凭据并推送到 `Download/deployment.local.properties`。你不需要手动打开 API Explorer 或复制 Token。平板中仍需手动选择「设置与连接 → 导入配置」。

脚本会自动打开并在终端打印这三个入口：

- IAM 用户管理：`https://console.huaweicloud.com/iam/#/iam/users`
- 我的 API 凭证：`https://console.huaweicloud.com/iam/#/mine/apiCredential`
- API Explorer：`https://console.huaweicloud.com/apiexplorer/#/openapi/IAM/doc?api=KeystoneCreateUserTokenByPassword`

IAM 用户页用于确认用户名、密码和权限；API 凭证页用于确认当前账号/区域；API Explorer 仅作为接口参考，脚本会自动调用，不需要手动复制 `X-Subject-Token`。使用 `-NoBrowser` 可禁止自动打开网页。

常用参数：

- `-Serial <serial>`：连接多台设备时指定平板。
- `-AdbPath <path>`：指定 `adb.exe`。
- `-ConfigFile <path>`：使用本机已有的 deployment 配置，不从平板读取。
- `-Region <region>`：覆盖配置中的区域，例如 `cn-north-4`。
- `-NoPush -OutputFile <path>`：只生成本机配置，不推送；生成文件必须留在本机，不能提交。
- `-NoBrowser`：不自动打开华为云网页。

不要把 AK、SK、Security Token、IAM Token 或生成的配置文件发到聊天、Issue 或 Git。已经暴露的临时凭据应先撤销，再重新签发。
