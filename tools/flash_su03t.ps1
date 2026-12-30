[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter()]
    [Alias('ComPort')]
    [ValidatePattern('^COM\d+$')]
    [string]$Port,

    [Parameter()]
    [string]$Firmware,

    [Parameter()]
    [string]$ToolDirectory,

    [Parameter()]
    [string]$LogDirectory,

    [Parameter()]
    [ValidateRange(30, 3600)]
    [int]$TimeoutSeconds = 600
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$moduleFlasher = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\1-STM32\flash_su03t.ps1')).Path
$parameters = @{}
foreach ($name in 'Port', 'Firmware', 'ToolDirectory', 'LogDirectory', 'TimeoutSeconds') {
    $value = Get-Variable -Name $name -ValueOnly
    if ($null -ne $value -and $value -ne '') { $parameters[$name] = $value }
}
& $moduleFlasher @parameters
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
