[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter()]
    [string]$SdkPath,

    [Parameter()]
    [string]$ConfigPath,

    [Parameter()]
    [string]$WslDistribution = 'Ubuntu-22.04',

    [Parameter()]
    [string]$ToolchainRoot,

    [Parameter()]
    [string]$ToolchainPrefix,

    [Parameter()]
    [switch]$Flash,

    [Parameter()]
    [ValidateSet('Release', 'Debug', 'Both')]
    [string]$Configuration = 'Release',

    [Parameter()]
    [switch]$Clean,

    [Parameter()]
    [Alias('ComPort')]
    [ValidatePattern('^COM\d+$')]
    [string]$Port
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($ToolchainRoot)) {
    $ToolchainRoot = Join-Path $PSScriptRoot 'toolchains\Andestech'
}
if ([string]::IsNullOrWhiteSpace($SdkPath)) {
    $SdkPath = Join-Path $PSScriptRoot 'local\uni_hb_m_solution\unione_lite_app_hb_m'
}

$builder = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\tools\build_su03t_local.ps1')).Path
$parameters = @{
    SdkPath = $SdkPath
    WslDistribution = $WslDistribution
    ToolchainRoot = $ToolchainRoot
    Configuration = $Configuration
    Clean = $Clean
}
if ($ConfigPath) {
    $parameters.ConfigPath = $ConfigPath
}
if ($ToolchainPrefix) {
    $parameters.ToolchainPrefix = $ToolchainPrefix
}
if ($Flash) {
    $parameters.Flash = $true
}
if ($Port) {
    $parameters.Port = $Port
}
if ($WhatIfPreference) {
    $parameters.WhatIf = $true
}

& $builder @parameters
$exitCode = if (Test-Path variable:LASTEXITCODE) { [int]$LASTEXITCODE } else { 0 }
if ($exitCode -ne 0) {
    exit $exitCode
}
