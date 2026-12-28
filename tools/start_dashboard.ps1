[CmdletBinding()]
param(
    [ValidateRange(1, 65535)]
    [int]$WebPort = 5678,

    [ValidateRange(1, 65535)]
    [int]$ApiPort = 5679,

    [switch]$NoBrowser
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$runtimeDir = Join-Path $repoRoot '1-STM32\artifacts\dashboard'
$null = New-Item -ItemType Directory -Path $runtimeDir -Force
$pidFile = Join-Path $runtimeDir 'dashboard-api.pid'
$python = (Get-Command python.exe -CommandType Application -TotalCount 1).Source

if ($WebPort -eq $ApiPort) {
    throw "大屏网页端口和 API 端口不能相同：$WebPort"
}

function Test-LocalPortInUse {
    param([int]$Port)

    $listener = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Where-Object { $_.LocalAddress -in '127.0.0.1', '0.0.0.0', '::' } |
        Select-Object -First 1
    return $null -ne $listener
}

if (Test-LocalPortInUse $ApiPort) {
    throw "大屏 API 端口 $ApiPort 已被占用。大屏约定使用网页 $WebPort、API $ApiPort，请先停止占用该端口的进程。"
}
if (Test-LocalPortInUse $WebPort) {
    throw "大屏网页端口 $WebPort 已被占用。大屏约定使用网页 $WebPort、API $ApiPort，请先停止占用该端口的进程。"
}

if (Test-Path -LiteralPath $pidFile) {
    $oldPid = [int](Get-Content -LiteralPath $pidFile -Raw).Trim()
    $oldProcess = Get-Process -Id $oldPid -ErrorAction SilentlyContinue
    if ($oldProcess) {
        throw "本地编排服务已经运行，PID $oldPid。先执行 .\tools\stop_dashboard.ps1。"
    }
    Remove-Item -LiteralPath $pidFile -Force
}

$apiLog = Join-Path $runtimeDir 'dashboard-api.log'
$apiErrorLog = Join-Path $runtimeDir 'dashboard-api.err.log'
$api = Start-Process -FilePath $python -ArgumentList @(
    (Join-Path $PSScriptRoot 'dev_dashboard.py'), '--host', '127.0.0.1', '--port', $ApiPort
) -WorkingDirectory $repoRoot -WindowStyle Hidden -RedirectStandardOutput $apiLog -RedirectStandardError $apiErrorLog -PassThru
$api.Id | Set-Content -LiteralPath $pidFile -Encoding ASCII

try {
    $previousDashboardApiPort = $env:DASHBOARD_API_PORT
    try {
        $env:DASHBOARD_API_PORT = "$ApiPort"
        & (Join-Path $repoRoot '3-Vue\start.ps1') -Port $WebPort
        if (!$?) { throw "Vue 启动失败" }
    } finally {
        $env:DASHBOARD_API_PORT = $previousDashboardApiPort
    }
} catch {
    if (!$api.HasExited) { Stop-Process -Id $api.Id -Force }
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
    throw
}

$url = "http://127.0.0.1:$WebPort/dashboard.html"
Write-Host "统一管理大屏已启动：$url"
Write-Host "本地编排接口：http://127.0.0.1:$ApiPort"
Write-Host "日志目录：$runtimeDir"
if (!$NoBrowser) { Start-Process $url }
