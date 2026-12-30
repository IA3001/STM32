[CmdletBinding()]
param(
    [string]$BuildDir = 'build',
    [switch]$Flash,
    [string]$ProbeSerial,
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'

function Invoke-Checked {
    param([string]$Label, [string]$ScriptPath, [hashtable]$Parameters = @{})

    Write-Host "==== $Label ===="
    & $ScriptPath @Parameters
    if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
        throw "$Label failed (exit $LASTEXITCODE)."
    }
}

$buildScript = Join-Path $PSScriptRoot 'build.ps1'
$testScript = Join-Path $PSScriptRoot 'test.ps1'
$flashScript = Join-Path $PSScriptRoot 'flash.ps1'

Invoke-Checked -Label "构建 1-STM32 ($BuildDir)" -ScriptPath $buildScript -Parameters @{ BuildDir = $BuildDir }

if (!$SkipTests) {
    Invoke-Checked -Label '运行 1-STM32 宿主测试' -ScriptPath $testScript
}

if ($Flash) {
    $flashParameters = @{ BuildDir = $BuildDir }
    if ($ProbeSerial) { $flashParameters.ProbeSerial = $ProbeSerial }
    Invoke-Checked -Label '烧录并校验 1-STM32' -ScriptPath $flashScript -Parameters $flashParameters
}

$result = if ($SkipTests) { '已完成构建。' } else { '已完成构建和测试。' }
Write-Host "1-STM32 $result 需要接入实板时显式追加 -Flash。"
