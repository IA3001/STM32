[CmdletBinding()]
param(
    [Parameter()]
    [string]$Firmware,

    [Parameter()]
    [Alias('ComPort')]
    [ValidatePattern('^COM\d+$')]
    [string]$Port,

    [Parameter()]
    [switch]$WhatIf
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$rootFlasher = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\tools\flash_su03t.ps1')).Path
if ([string]::IsNullOrWhiteSpace($Firmware)) {
    $Firmware = Join-Path $PSScriptRoot '..\local\uni_hb_m_solution\unione_lite_app_hb_m\output\uni_app_release_update.bin'
    if (-not (Test-Path -LiteralPath $Firmware -PathType Leaf)) {
        throw "没有找到本地 SDK 固件：$Firmware。先运行 ..\tools\build_su03t_local.ps1。"
    }
}

$flashParameters = @{ Firmware = $Firmware }
if ($Port) {
    $flashParameters.Port = $Port
}
if ($WhatIf) {
    $flashParameters.WhatIf = $true
}

& $rootFlasher @flashParameters
$exitCode = if (Test-Path variable:LASTEXITCODE) { [int]$LASTEXITCODE } else { 0 }
if ($exitCode -ne 0) {
    exit $exitCode
}
