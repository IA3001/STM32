[CmdletBinding()]
param(
    [string]$EnvFile = (Join-Path $PSScriptRoot '.env'),
    [string]$Serial,
    [string]$AdbPath,
    [string]$ConfigFile,
    [switch]$NoPush
)

$ErrorActionPreference = 'Stop'

function Import-DotEnv {
    param([string]$Path)

    if (!(Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "找不到环境文件 $Path。请先复制 .env.example 为 .env 并填写本机凭据。"
    }

    $values = @{}
    foreach ($line in Get-Content -LiteralPath $Path -Encoding UTF8) {
        $text = $line.Trim()
        if (!$text -or $text.StartsWith('#')) { continue }
        if ($text -notmatch '^(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$') { continue }

        $key = $Matches[1]
        $value = $Matches[2].Trim()
        if ($value.Length -ge 2 -and $value.StartsWith('"') -and $value.EndsWith('"')) {
            $value = $value.Substring(1, $value.Length - 2).Replace('\n', "`n").Replace('\r', "`r").Replace('\"', '"')
        } elseif ($value.Length -ge 2 -and $value.StartsWith("'") -and $value.EndsWith("'")) {
            $value = $value.Substring(1, $value.Length - 2).Replace("''", "'")
        } else {
            $value = ($value -split '\s+#', 2)[0].TrimEnd()
        }
        $values[$key] = $value
    }
    return $values
}

function Require-EnvValue {
    param([hashtable]$Values, [string]$Name)
    if (!$Values.ContainsKey($Name) -or [string]::IsNullOrWhiteSpace([string]$Values[$Name])) {
        throw "缺少 .env 配置项 $Name。"
    }
    return [string]$Values[$Name]
}

$config = Import-DotEnv $EnvFile
$account = Require-EnvValue $config 'HUAWEI_CLOUD_ACCOUNT'
$username = Require-EnvValue $config 'HUAWEI_IAM_USERNAME'
$password = Require-EnvValue $config 'HUAWEI_IAM_PASSWORD'
$region = if ($config.ContainsKey('HUAWEI_IAM_REGION') -and $config.HUAWEI_IAM_REGION) { $config.HUAWEI_IAM_REGION } else { 'cn-north-4' }

if (!$Serial -and $config.ContainsKey('ANDROID_SERIAL')) { $Serial = [string]$config.ANDROID_SERIAL }
if (!$AdbPath -and $config.ContainsKey('ANDROID_ADB_PATH')) { $AdbPath = [string]$config.ANDROID_ADB_PATH }
if (!$ConfigFile -and $config.ContainsKey('TABLET_CONFIG_FILE')) { $ConfigFile = [string]$config.TABLET_CONFIG_FILE }

$script = Join-Path $PSScriptRoot 'tools\smartmine-config.ps1'
if (!(Test-Path -LiteralPath $script -PathType Leaf)) {
    throw "找不到平板配置脚本 $script。"
}

$names = @('HUAWEI_IAM_PASSWORD')
$old = @{}
try {
    $old['HUAWEI_IAM_PASSWORD'] = [Environment]::GetEnvironmentVariable('HUAWEI_IAM_PASSWORD', 'Process')
    [Environment]::SetEnvironmentVariable('HUAWEI_IAM_PASSWORD', $password, 'Process')

    $args = @('-FromEnvironment', '-DomainName', $account, '-IamUsername', $username, '-Region', $region)
    if ($Serial) { $args += @('-Serial', $Serial) }
    if ($AdbPath) { $args += @('-AdbPath', $AdbPath) }
    if ($ConfigFile) { $args += @('-ConfigFile', $ConfigFile) }
    if ($NoPush) { $args += '-NoPush' }
    $args += '-NoBrowser'

    Write-Host '正在从根目录 .env 获取 12 小时临时凭据并刷新平板配置...' -ForegroundColor Cyan
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $script @args
    if ($LASTEXITCODE -ne 0) { throw "平板凭据刷新失败，退出码 $LASTEXITCODE。" }
    if ($NoPush) {
        Write-Host '已生成本机配置。未推送到平板，因为传入了 -NoPush。' -ForegroundColor Yellow
    } else {
        Write-Host '平板配置已上传到 Download/deployment.local.properties。' -ForegroundColor Green
        Write-Host '平板端仍需在“设置与连接 → 导入配置”选择这个文件。' -ForegroundColor Yellow
    }
} finally {
    [Environment]::SetEnvironmentVariable('HUAWEI_IAM_PASSWORD', $old['HUAWEI_IAM_PASSWORD'], 'Process')
    $password = $null
}
