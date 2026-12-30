[CmdletBinding()]
param(
    [string]$Serial,
    [string]$SdkDir
)

$ErrorActionPreference = 'Stop'
$startScript = Join-Path $PSScriptRoot 'START.ps1'
$parameters = @{ Stop = $true }
if ($Serial) { $parameters.Serial = $Serial }
if ($SdkDir) { $parameters.SdkDir = $SdkDir }

& $startScript @parameters
if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
    throw "2-HMI stop failed (exit $LASTEXITCODE)."
}
