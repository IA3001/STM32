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

这个 SDK 是通用工程，不是一个产品对应一个 SDK。产品差异放在 SDK 内的 `tools/scripts/custom_config.json`、资源文件和 `user/` 代码中。当前 SDK 的配置已经包含“欢迎使用智慧矿卡”。

SDK 和 Andes 工具链都属于本机部署依赖。SDK 不提交到 Git，统一放在 `1-STM32/local/uni_hb_m_solution/`。从厂家下载 SDK 后，保持 `unione_lite_app_hb_m/build.sh`、`unione_lite_app_hb_m/build/` 和 `unione_lite_app_hb_m/tools/scripts/custom_config.json` 这些路径，再把整个 `uni_hb_m_solution` 目录放入 `1-STM32/local/`。官方升级工具也放在 SDK 的 `image_demo/Hummingbird-M-Update-Tool/` 下。

```powershell
Set-Location D:\Code\STM32\1-STM32
Test-Path .\local\uni_hb_m_solution\unione_lite_app_hb_m\build.sh
Test-Path .\local\uni_hb_m_solution\unione_lite_app_hb_m\tools\scripts\custom_config.json
```

仓库提供本地构建入口。它会检查 SDK 结构、读取启动语音配置，在 WSL 中调用 SDK 的构建规则，最后定位 UART 升级产物：

```text
output/uni_app_release.bin
output/uni_app_release_update.bin
```

先做依赖检查，不修改 SDK：

```powershell
Set-Location D:\Code\STM32
.\1-STM32\build_su03t.ps1 -WhatIf
```

依赖齐全后本地编译：

```powershell
.\1-STM32\build_su03t.ps1
```

构建入口已经处理 Windows PowerShell 5.1 到 WSL 的命令传递。直接运行上面的 PowerShell 脚本即可，不要手动把整段构建命令拼接到 `bash -lc`。这样可以避免 `.DEFAULT_GOAL := all` 被 PowerShell 拆开后出现 `:=: -c: line 2` 的错误。

编译并在编译完成后进入烧录流程：

```powershell
.\1-STM32\build_su03t.ps1 -Flash
```

需要指定另一个通用 SDK 或配置文件时：

```powershell
.\1-STM32\build_su03t.ps1 `
  -SdkPath 'D:\path\to\unione_lite_app_hb_m' `
  -ConfigPath 'D:\path\to\custom_config.json' `
  -Flash
```

构建入口等价于 SDK 自带的 Linux 命令：

```bash
cd /path/to/unione_lite_app_hb_m
export CROSS_COMPILE=/opt/Andestech/BSPv422/toolchains/nds32le-elf-mculib-v3s/bin/nds32le-elf-
bash build.sh update
```

本地环境需要 WSL 发行版、bash、make、Python 2 和 Andes NDS32 交叉编译器。仓库提供工具链准备脚本：

```powershell
Set-Location D:\Code\STM32\1-STM32
.\setup-nds32-toolchain.ps1
```

脚本把工具链放到 `1-STM32/toolchains/Andestech/`，在 WSL 中保留符号链接和可执行权限，并安装 Python 2、32 位运行库。构建脚本会优先使用这个目录中的工具链。`1-STM32/local/jx_firm/jx_su_03t_release_update.bin` 仍是厂家基础固件，不能替代本地构建产物。

默认只编译 release UART update 固件，并保留中间目标文件供下次增量编译。首次构建或修改底层编译选项后使用 `-Clean`，需要同时生成 release 和 debug 时使用 `-Configuration Both`：

```powershell
.\1-STM32\build_su03t.ps1 -Clean
.\1-STM32\build_su03t.ps1 -Configuration Both
```

编译产物可以直接交给烧录脚本：

```powershell
.\tools\flash_su03t.ps1 `
  -Firmware 'D:\Code\STM32\1-STM32\local\uni_hb_m_solution\unione_lite_app_hb_m\output\uni_app_release_update.bin' `
  -WhatIf
```

官方基础工具目录可以使用下面的路径：

```text
D:\Code\STM32\1-STM32\local\uni_hb_m_solution\image_demo\Hummingbird-M-Update-Tool
```

`D:\Code\STM32\1-STM32\local\jx_firm\jx_su_03t_release_update.bin` 是厂家基础升级固件，不包含平台导入的产品配置。脚本会拒绝直接烧录它。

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
- 运行日志写入 `1-STM32/artifacts/su03t-flash/`，包含端口、固件大小、SHA-256 和官方工具状态。

真实升级仍需记录语音板上电、官方工具“下载完成”状态和启动语音回读。当前仓库只验证了脚本的参数校验、临时工具目录和无设备失败路径，没有把平台生成的产品固件写入真实语音板。
