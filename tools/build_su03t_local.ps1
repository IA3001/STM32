[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter()]
    [string]$SdkPath,

    [Parameter()]
    [string]$ConfigPath,

    [Parameter()]
    [string]$WslDistribution = 'Ubuntu-22.04',

    [Parameter()]
    [string]$ToolchainRoot,

    [Parameter()]
    [string]$ToolchainPrefix,

    [Parameter()]
    [switch]$Flash,

    [Parameter()]
    [ValidateSet('Release', 'Debug', 'Both')]
    [string]$Configuration = 'Release',

    [Parameter()]
    [switch]$Clean,

    [Parameter()]
    [Alias('ComPort')]
    [ValidatePattern('^COM\d+$')]
    [string]$Port,

    [Parameter()]
    [string]$FlasherPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($FlasherPath)) {
    $FlasherPath = Join-Path $PSScriptRoot '..\1-STM32\flash_su03t.ps1'
}
if ([string]::IsNullOrWhiteSpace($SdkPath)) {
    $SdkPath = Join-Path $PSScriptRoot '..\1-STM32\local\uni_hb_m_solution\unione_lite_app_hb_m'
}
if ([string]::IsNullOrWhiteSpace($ToolchainRoot)) {
    $ToolchainRoot = Join-Path $PSScriptRoot '..\1-STM32\toolchains\Andestech'
}

function ConvertTo-WslPath {
    param([string]$WindowsPath)

    $fullPath = [System.IO.Path]::GetFullPath($WindowsPath)
    if ($fullPath -notmatch '^(?<drive>[A-Za-z]):\\(?<path>.*)$') {
        throw "SDK 路径必须位于本机盘符下，当前路径：$fullPath"
    }
    $wslPath = $Matches.path.Replace('\', '/')
    return "/mnt/$($Matches.drive.ToLowerInvariant())/$wslPath"
}

function Resolve-ToolchainPrefix {
    param(
        [string]$Root,
        [string]$ExplicitPrefix
    )

    if ($ExplicitPrefix) {
        return $ExplicitPrefix
    }

    $windowsPrefix = Join-Path $Root 'BSPv422\toolchains\nds32le-elf-mculib-v3s\bin\nds32le-elf-'
    $windowsGcc = "${windowsPrefix}gcc"
    if (Test-Path -LiteralPath $windowsGcc -PathType Leaf) {
        return ConvertTo-WslPath -WindowsPath $windowsPrefix
    }

    return '/opt/Andestech/BSPv422/toolchains/nds32le-elf-mculib-v3s/bin/nds32le-elf-'
}

function Invoke-WslCommand {
    param([string]$Command)

    # Passing a long shell command as a native argument is unreliable in
    # Windows PowerShell 5.1. In particular, quotes around `:=` can be
    # re-tokenized before bash receives them. Encode the script first so the
    # native argument contains only shell-safe base64 characters.
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    $encodedCommand = [Convert]::ToBase64String($utf8.GetBytes($Command.Trim()))
    $launcher = "echo $encodedCommand | base64 -d | bash"
    & wsl.exe -d $WslDistribution -- bash -lc $launcher
    if ($LASTEXITCODE -ne 0) {
        throw "WSL 构建命令失败，退出码：$LASTEXITCODE"
    }
}

try {
    $resolvedSdkPath = (Resolve-Path -LiteralPath $SdkPath).Path
    $buildScript = Join-Path $resolvedSdkPath 'build.sh'
    $makefile = Join-Path $resolvedSdkPath 'build\makefile'
    $sdkConfigPath = Join-Path $resolvedSdkPath 'tools\scripts\custom_config.json'

    foreach ($requiredPath in @($buildScript, $makefile, $sdkConfigPath)) {
        if (-not (Test-Path -LiteralPath $requiredPath -PathType Leaf)) {
            throw "SDK 缺少必要文件：$requiredPath"
        }
    }

    if ($ConfigPath) {
        $resolvedConfigPath = (Resolve-Path -LiteralPath $ConfigPath).Path
        if ($resolvedConfigPath -ne [System.IO.Path]::GetFullPath($sdkConfigPath)) {
            Copy-Item -LiteralPath $resolvedConfigPath -Destination $sdkConfigPath -Force
            Write-Host "已使用配置：$resolvedConfigPath"
        }
    }

    $configJson = [System.IO.File]::ReadAllText($sdkConfigPath)
    if ($PSVersionTable.PSVersion.Major -ge 6) {
        $config = $configJson | ConvertFrom-Json
        $welcomeText = $config.local.welcome.text
    } else {
        Add-Type -AssemblyName System.Web.Extensions
        $configSerializer = New-Object System.Web.Script.Serialization.JavaScriptSerializer
        $config = $configSerializer.DeserializeObject($configJson)
        $welcomeText = $config['local']['welcome']['text']
    }
    if ([string]::IsNullOrWhiteSpace($welcomeText)) {
        throw "custom_config.json 缺少 local.welcome.text：$sdkConfigPath"
    }

    $sdkWslPath = ConvertTo-WslPath -WindowsPath $resolvedSdkPath
    $ToolchainPrefix = Resolve-ToolchainPrefix -Root $ToolchainRoot -ExplicitPrefix $ToolchainPrefix
    $toolchainGcc = "${ToolchainPrefix}gcc"
    $toolchainObjcopy = "${ToolchainPrefix}objcopy"
    $preflight = "set -e; test -x '$toolchainGcc'; test -x '$toolchainObjcopy'; command -v python >/dev/null; python -c 'import sys; raise SystemExit(0 if sys.version_info[0] == 2 else 1)'; command -v bash >/dev/null; command -v make >/dev/null"

    Write-Host "SDK：$resolvedSdkPath"
    Write-Host "启动语音：$welcomeText"
    Write-Host "WSL：$WslDistribution"
    Write-Host "交叉编译器：$ToolchainPrefix"

    & wsl.exe -d $WslDistribution -- bash -lc $preflight
    if ($LASTEXITCODE -ne 0) {
        throw "构建依赖不完整。WSL 需要 bash、make、Python 2，以及 Andes NDS32 工具链：$ToolchainPrefix"
    }

    $configurationName = $Configuration.ToLowerInvariant()
    $buildDescription = "使用通用 SU-03T SDK 编译 $Configuration UART update 固件"
    if ($Configuration -eq 'Both') {
        $buildDescription = '使用通用 SU-03T SDK 编译 release/debug UART update 固件'
    }
    if (-not $PSCmdlet.ShouldProcess($resolvedSdkPath, $buildDescription)) {
        Write-Host 'WhatIf 预检查完成，未修改 SDK，未编译固件，未烧录设备。'
        return
    }

    if ($Configuration -eq 'Both') {
        $buildCommandParts = @(
            'set -e'
            ('cd "{0}"' -f $sdkWslPath)
            ('export CROSS_COMPILE="{0}"' -f $ToolchainPrefix)
            'if [ -f makefile.init ]; then bash build.sh update; else printf "%s\n" ".DEFAULT_GOAL := all" > makefile.init; trap "rm -f makefile.init" EXIT; bash build.sh update; fi'
        )
        $buildCommand = $buildCommandParts -join '; '
    } else {
        $cleanCommand = if ($Clean) { 'make -C build clean OTA_UPDATE=TRUE;' } else { '' }
        $buildCommandParts = @(
            'set -e'
            ('cd "{0}"' -f $sdkWslPath)
            ('export CROSS_COMPILE="{0}"' -f $ToolchainPrefix)
            'if [ -f makefile.init ]; then :; else printf "%s\n" ".DEFAULT_GOAL := all" > makefile.init; trap "rm -f makefile.init" EXIT; fi'
            ('rm -f output/uni_app_{0}_update.bin' -f $configurationName)
            ('cp tools/scripts/config_{0}.bin tools/scripts/config.bin' -f $configurationName)
            ('cp tools/scripts/aik_{0}.json tools/scripts/aik.json' -f $configurationName)
            'cd tools/scripts'
            'python res_build_tool.py manual'
            'cd -'
            ($cleanCommand + 'make -C build all OTA_UPDATE=TRUE')
            ('mv -f output/uni_app.bin output/uni_app_{0}.bin' -f $configurationName)
            ('dd if=output/uni_app_{0}.bin of=output/uni_app_{0}_update.bin bs=1k skip=64' -f $configurationName, $configurationName)
        )
        $buildCommand = $buildCommandParts -join '; '
    }
    Invoke-WslCommand -Command $buildCommand

    $artifactConfiguration = if ($Configuration -eq 'Both') { 'release' } else { $configurationName }
    $artifact = Join-Path $resolvedSdkPath "output\uni_app_${artifactConfiguration}_update.bin"
    if (-not (Test-Path -LiteralPath $artifact -PathType Leaf)) {
        throw "SDK 构建完成但没有找到产物：$artifact"
    }
    $artifactInfo = Get-Item -LiteralPath $artifact
    if ($artifactInfo.Length -le 0) {
        throw "SDK 生成了空固件：$artifact"
    }

    Write-Host "构建完成：$artifact"
    Write-Host "固件大小：$($artifactInfo.Length) bytes"

    if ($Flash) {
        $flashParameters = @{ Firmware = $artifact }
        if ($Port) {
            $flashParameters.Port = $Port
        }
        if ($WhatIfPreference) {
            $flashParameters.WhatIf = $true
        }
        & $FlasherPath @flashParameters
        $exitCode = if (Test-Path variable:LASTEXITCODE) { [int]$LASTEXITCODE } else { 0 }
        if ($exitCode -ne 0) {
            throw "烧录脚本失败，退出码：$exitCode"
        }
    }
}
catch {
    Write-Error $_.Exception.Message
    exit 1
}
