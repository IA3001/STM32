[CmdletBinding(SupportsShouldProcess)]
param(
    [ValidateRange(1, 65535)]
    [int]$WebPort = 5173
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$pidFile = Join-Path $repoRoot '1-STM32\artifacts\dashboard\dashboard-api.pid'

& (Join-Path $repoRoot '3-Vue\stop.ps1') -Port $WebPort

if (Test-Path -LiteralPath $pidFile) {
    $apiPid = [int](Get-Content -LiteralPath $pidFile -Raw).Trim()
    $api = Get-Process -Id $apiPid -ErrorAction SilentlyContinue
    if ($api -and $PSCmdlet.ShouldProcess("本地编排服务 PID $apiPid", '停止')) {
        Stop-Process -Id $apiPid -Force
        Write-Host "本地编排服务已停止：PID $apiPid"
    }
    Remove-Item -LiteralPath $pidFile -Force
}
