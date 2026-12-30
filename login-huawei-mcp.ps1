[CmdletBinding()]
param(
    [string]$EnvFile = (Join-Path $PSScriptRoot '.env'),
    [string]$TokenFile = (Join-Path $env:USERPROFILE '.codex\iotda-roma\iam-token.dpapi')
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
$projectName = if ($config.ContainsKey('HUAWEI_IAM_PROJECT_NAME') -and $config.HUAWEI_IAM_PROJECT_NAME) { $config.HUAWEI_IAM_PROJECT_NAME } else { $region }
$projectId = if ($config.ContainsKey('IOTDA_PROJECT_ID')) { [string]$config.IOTDA_PROJECT_ID } else { '' }

$authScript = Join-Path $PSScriptRoot 'tools\mcp\login_huawei_mcp.py'
if (!(Test-Path -LiteralPath $authScript -PathType Leaf)) {
    throw "找不到 MCP 登录辅助脚本 $authScript。"
}

$uv = Get-Command uv.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
$python = Get-Command python.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
$venvPython = Join-Path $PSScriptRoot '.venv-mcp\Scripts\python.exe'
$runner = $null
$runnerArgs = @()
if ($uv) {
    $runner = $uv.Source
    $runnerArgs = @('run', '--script', $authScript, '--token-file', $TokenFile)
} elseif (Test-Path -LiteralPath $venvPython -PathType Leaf) {
    $runner = $venvPython
    $runnerArgs = @($authScript, '--token-file', $TokenFile)
} elseif ($python) {
    $runner = $python.Source
    $runnerArgs = @($authScript, '--token-file', $TokenFile)
} else {
    throw '找不到 uv 或 python.exe。请安装 uv，或先创建根目录 .venv-mcp。'
}

$names = @(
    'HUAWEI_CLOUD_ACCOUNT', 'HUAWEI_IAM_USERNAME', 'HUAWEI_IAM_PASSWORD',
    'HUAWEI_IAM_REGION', 'HUAWEI_IAM_PROJECT_NAME', 'IOTDA_PROJECT_ID'
)
$old = @{}
try {
    foreach ($name in $names) {
        $old[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
    }
    [Environment]::SetEnvironmentVariable('HUAWEI_CLOUD_ACCOUNT', $account, 'Process')
    [Environment]::SetEnvironmentVariable('HUAWEI_IAM_USERNAME', $username, 'Process')
    [Environment]::SetEnvironmentVariable('HUAWEI_IAM_PASSWORD', $password, 'Process')
    [Environment]::SetEnvironmentVariable('HUAWEI_IAM_REGION', $region, 'Process')
    [Environment]::SetEnvironmentVariable('HUAWEI_IAM_PROJECT_NAME', $projectName, 'Process')
    [Environment]::SetEnvironmentVariable('IOTDA_PROJECT_ID', $projectId, 'Process')

    Write-Host '正在使用根目录 .env 登录华为云 MCP...' -ForegroundColor Cyan
    & $runner @runnerArgs
    if ($LASTEXITCODE -ne 0) { throw "MCP 登录失败，退出码 $LASTEXITCODE。" }
    if (!(Test-Path -LiteralPath $TokenFile -PathType Leaf)) {
        throw "登录命令已结束，但未找到 DPAPI Token 文件 $TokenFile。"
    }
    Write-Host "华为云 MCP 登录完成，Token 已由 Windows DPAPI 保存到 $TokenFile。" -ForegroundColor Green
} finally {
    foreach ($name in $names) {
        [Environment]::SetEnvironmentVariable($name, $old[$name], 'Process')
    }
    $password = $null
}
