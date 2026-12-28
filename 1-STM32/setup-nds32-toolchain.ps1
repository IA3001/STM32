[CmdletBinding()]
param(
    [Parameter()]
    [string]$Destination,

    [Parameter()]
    [string]$WslDistribution = 'Ubuntu-22.04',

    [Parameter()]
    [switch]$SkipWslDependencies
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($Destination)) {
    $Destination = Join-Path $PSScriptRoot 'toolchains\Andestech'
}

function ConvertTo-WslPath {
    param([string]$WindowsPath)

    $fullPath = [System.IO.Path]::GetFullPath($WindowsPath)
    if ($fullPath -notmatch '^(?<drive>[A-Za-z]):\\(?<path>.*)$') {
        throw "工具链路径必须位于本机盘符下：$fullPath"
    }
    return "/mnt/$($Matches.drive.ToLowerInvariant())/$($Matches.path.Replace('\', '/'))"
}

$git = Get-Command git -CommandType Application -ErrorAction SilentlyContinue
if (-not $git) {
    throw '找不到 git。请先安装 Git for Windows。'
}

$destinationPath = [System.IO.Path]::GetFullPath($Destination)
$parentPath = Split-Path -Parent $destinationPath
New-Item -ItemType Directory -Path $parentPath -Force | Out-Null

if (Test-Path -LiteralPath (Join-Path $destinationPath '.git') -PathType Container) {
    & $git.Source -C $destinationPath fetch --depth 1 origin master
    if ($LASTEXITCODE -ne 0) { throw '工具链仓库更新失败。' }
    & $git.Source -C $destinationPath reset --hard FETCH_HEAD
    if ($LASTEXITCODE -ne 0) { throw '工具链仓库同步失败。' }
} elseif (Test-Path -LiteralPath $destinationPath) {
    throw "目标目录已存在但不是工具链 Git 仓库：$destinationPath"
} else {
    & $git.Source clone --depth 1 --branch master 'https://github.com/Ai-Thinker-AIoT/Andestech.git' $destinationPath
    if ($LASTEXITCODE -ne 0) { throw '工具链下载失败。' }
}

$wslPath = ConvertTo-WslPath -WindowsPath $destinationPath
$toolchain = "$wslPath/BSPv422/toolchains/nds32le-elf-mculib-v3s"

if (-not $SkipWslDependencies) {
    & wsl.exe -d $WslDistribution -u root -- bash -lc 'apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y python2 python2.7 libc6-i386 lib32z1 && ln -sf /usr/bin/python2 /usr/local/bin/python'
    if ($LASTEXITCODE -ne 0) { throw 'WSL 依赖安装失败。' }
}

& wsl.exe -d $WslDistribution -- bash -lc "cd '$wslPath' && git config core.symlinks true && git checkout -f && chmod +x '$toolchain/bin/'nds32le-elf-* '$toolchain/nds32le-elf/bin/'* && test -x '$toolchain/bin/nds32le-elf-gcc'"
if ($LASTEXITCODE -ne 0) { throw '工具链符号链接或可执行权限修复失败。' }

& wsl.exe -d $WslDistribution -- bash -lc "'$toolchain/bin/nds32le-elf-gcc' --version | head -n 1; '$toolchain/bin/nds32le-elf-gcc' -dumpmachine; python --version"
if ($LASTEXITCODE -ne 0) { throw '工具链验证失败。' }

Write-Host "工具链已准备：$destinationPath"
Write-Host "构建脚本会自动使用：$toolchain/bin/nds32le-elf-"
