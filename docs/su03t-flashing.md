# SU-03T 语音板串口升级

仓库中的 `tools/flash_su03t.ps1` 是官方 `UniOneUpdateTool.exe` 的安全包装脚本。它负责检查固件类型、计算 SHA-256、明确选择串口、复制临时工具目录、自动选择端口、点击官方工具的“烧录”，并保存升级日志。升级握手仍由官方工具执行。

## 使用

先确认语音板未上电，再做无写入预检查：

```powershell
Set-Location D:\Code\STM32
.\tools\flash_su03t.ps1 `
  -Firmware 'D:\path\to\智能公元平台下载的智慧矿卡固件_update.bin' `
  -WhatIf
```

预检查通过后运行：

```powershell
.\tools\flash_su03t.ps1 `
  -Firmware 'D:\path\to\智能公元平台下载的智慧矿卡固件_update.bin'
```

脚本会列出当前串口。只有一个串口时自动使用它，有多个串口时输入连接 SU-03T 的端口编号。也可以显式传入 `-Port COMx`。选择成功后按提示确认语音板未上电，再按 Enter。此时给语音板上电，官方工具会自动开始升级。

官方基础工具目录可以使用下面的路径：

```text
D:\Code\STM32\local\uni_hb_m_solution\image_demo\Hummingbird-M-Update-Tool
```

`D:\Code\STM32\local\jx_firm\jx_su_03t_release_update.bin` 是厂家基础升级固件，不包含平台导入的产品配置。脚本会拒绝直接烧录它。

路径不同的机器可以显式传入：

```powershell
.\tools\flash_su03t.ps1 `
  -Firmware 'D:\path\to\platform-generated-voice-firmware_update.bin' `
  -ToolDirectory 'D:\path\to\Hummingbird-M-Update-Tool'
```

## 约束

- 必须使用智能公元平台根据产品版本生成且文件名以 `_update.bin` 结尾的串口升级固件。
- `jx_su_03t_release.bin` 是烧录器专用固件，脚本会拒绝使用它。
- `jx_su_03t_release_update.bin` 是厂家基础升级固件，脚本会拒绝使用它。
- 检测到多个串口时脚本会列出端口并让你选择，也可以显式传入 `-Port`。
- `COM7` 之前用于 STM32 回读，不能因为它存在就把它当作 SU-03T 升级端口。
- 运行日志写入 `artifacts/su03t-flash/`，包含端口、固件大小、SHA-256 和官方工具状态。

真实升级仍需记录语音板上电、官方工具“下载完成”状态和启动语音回读。当前仓库只验证了脚本的参数校验、临时工具目录和无设备失败路径，没有把平台生成的产品固件写入真实语音板。
