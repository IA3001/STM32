[CmdletBinding()]
param(
    [ValidateRange(1, 65535)]
    [int]$CanPort = 8765
)

$ErrorActionPreference = 'Stop'
$canStop = Join-Path $PSScriptRoot 'can-simulator\STOP.ps1'
if (Test-Path -LiteralPath $canStop -PathType Leaf) {
    & $canStop -Port $CanPort
    if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
        throw "CAN simulator stop failed (exit $LASTEXITCODE)."
    }
}

Write-Host '1-STM32 固件没有常驻进程。已停止本模块的 CAN 仿真服务。'
