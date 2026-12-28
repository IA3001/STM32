# SU-03T 语音板串口升级

仓库中的 `tools/flash_su03t.ps1` 是官方 `UniOneUpdateTool.exe` 的安全包装脚本。它负责检查固件类型、计算 SHA-256、明确选择串口、复制临时工具目录、自动选择端口、点击官方工具的“烧录”，并保存升级日志。升级握手仍由官方工具执行。

## 使用

把要烧录的产品固件放到一个单独目录。脚本默认读取当前目录的 `.bin` 文件。只有一个文件时自动使用它，多个文件时让你选择。

先确认语音板未上电，再做无写入预检查：

```powershell
Set-Location D:\path\to\固件目录
C:\Users\N\.codex\worktrees\abd1\STM32\tools\flash_su03t.ps1 `
  -WhatIf
```

预检查通过后运行：

```powershell
C:\Users\N\.codex\worktrees\abd1\STM32\tools\flash_su03t.ps1
```

脚本先选择当前目录的 `.bin` 文件，再列出当前串口。只有一个串口时自动使用它，有多个串口时输入连接 SU-03T 的端口编号。选择成功后按提示确认语音板未上电，再按 Enter。此时给语音板上电，官方工具会自动开始升级。

需要时仍可显式传入 `-Firmware` 和 `-Port COMx`。

## 使用厂家 SDK 构建

SDK 目录中的 `tools/scripts/custom_config.json` 已包含“欢迎使用智慧矿卡”。SDK 的 `build.sh update` 会先生成资源，再编译固件，最后产生：

```text
output/uni_app_release.bin
output/uni_app_release_update.bin
```

在 SDK 提供的 Linux 构建环境中执行：

```bash
cd /path/to/unione_lite_app_hb_m
export CROSS_COMPILE=/opt/Andestech/BSPv422/toolchains/nds32le-elf-mculib-v3s/bin/nds32le-elf-
bash build.sh update
```

然后把生成的 `output/uni_app_release_update.bin` 交给本页的烧录脚本：

```powershell
.\tools\flash_su03t.ps1 `
  -Firmware 'D:\path\to\unione_lite_app_hb_m\output\uni_app_release_update.bin' `
  -WhatIf
```

这份 SDK 的 `res_build_tool.py` 是 Python 2 语法，构建机还需要 Andes NDS32 交叉编译器。当前 Windows 本机只有 Python 3，WSL 中也没有 `/opt/Andestech` 工具链，因此本机暂时不能直接编译 SDK。没有这两个依赖时，继续烧录 `jx_su_03t_release_update.bin` 不会带入定制语音。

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
