[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter()]
    [string]$SdkPath = 'D:\Code\STM32\local\uni_hb_m_solution\unione_lite_app_hb_m',

    [Parameter()]
    [string]$ConfigPath,

    [Parameter()]
    [string]$WslDistribution = 'Ubuntu-22.04',

    [Parameter()]
    [string]$ToolchainPrefix = '/opt/Andestech/BSPv422/toolchains/nds32le-elf-mculib-v3s/bin/nds32le-elf-',

    [Parameter()]
    [switch]$Flash,

    [Parameter()]
    [Alias('ComPort')]
    [ValidatePattern('^COM\d+$')]
    [string]$Port,

    [Parameter()]
    [string]$FlasherPath = (Join-Path $PSScriptRoot 'flash_su03t.ps1')
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function ConvertTo-WslPath {
    param([string]$WindowsPath)

    $fullPath = [System.IO.Path]::GetFullPath($WindowsPath)
    if ($fullPath -notmatch '^(?<drive>[A-Za-z]):\\(?<path>.*)$') {
        throw "SDK 路径必须位于本机盘符下，当前路径：$fullPath"
    }
    $wslPath = $Matches.path.Replace('\', '/')
    return "/mnt/$($Matches.drive.ToLowerInvariant())/$wslPath"
}

function Invoke-WslCommand {
    param([string]$Command)

    & wsl.exe -d $WslDistribution -- bash -lc $Command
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

    $config = Get-Content -LiteralPath $sdkConfigPath -Raw | ConvertFrom-Json
    $welcomeText = $config.local.welcome.text
    if ([string]::IsNullOrWhiteSpace($welcomeText)) {
        throw "custom_config.json 缺少 local.welcome.text：$sdkConfigPath"
    }

    $sdkWslPath = ConvertTo-WslPath -WindowsPath $resolvedSdkPath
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

    if (-not $PSCmdlet.ShouldProcess($resolvedSdkPath, '使用通用 SU-03T SDK 编译 release/debug UART update 固件')) {
        Write-Host 'WhatIf 预检查完成，未修改 SDK，未编译固件，未烧录设备。'
        return
    }

    $buildCommand = "set -e; cd '$sdkWslPath'; export CROSS_COMPILE='$ToolchainPrefix'; bash build.sh update"
    Invoke-WslCommand -Command $buildCommand

    $artifact = Join-Path $resolvedSdkPath 'output\uni_app_release_update.bin'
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
        $flashArgs = @('-Firmware', $artifact)
        if ($Port) {
            $flashArgs += @('-Port', $Port)
        }
        if ($WhatIfPreference) {
            $flashArgs += '-WhatIf'
        }
        & $FlasherPath @flashArgs
        if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
            throw "烧录脚本失败，退出码：$LASTEXITCODE"
        }
    }
}
catch {
    Write-Error $_.Exception.Message
    exit 1
}
