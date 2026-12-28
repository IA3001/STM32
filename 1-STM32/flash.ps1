[CmdletBinding(SupportsShouldProcess)]
param(
    [switch]$SilentCan,
    [switch]$BenchCanAck,
    [string]$BuildDir,
    [ValidatePattern('^[A-Za-z0-9_-]+$')]
    [string]$ProbeSerial
)

$ErrorActionPreference = 'Stop'
if ($BenchCanAck) { Write-Warning '-BenchCanAck is deprecated; the default image is already a normal CAN node.' }
. (Join-Path $PSScriptRoot 'stm32-paths.ps1')
$paths = Get-Stm32Paths -SilentCan:$SilentCan -BenchCanAck:$BenchCanAck -BuildDir $BuildDir
$image = Join-Path $paths.Build 'mining_truck.hex'
if (!(Test-Path -LiteralPath $image -PathType Leaf)) {
    throw "Firmware not found: $image. Run build.ps1 or build.bat with the same options first."
}

$openOcd = $env:STM32_OPENOCD
if (!$openOcd) {
    $openOcd = (Get-Command openocd -CommandType Application -TotalCount 1 -ErrorAction SilentlyContinue).Source
}
if (!$openOcd -and (Test-Path -LiteralPath $paths.Toolchains -PathType Container)) {
    $openOcd = Get-ChildItem -LiteralPath $paths.Toolchains -Directory -Filter 'xpack-openocd-*' |
        Sort-Object Name -Descending |
        ForEach-Object { Join-Path $_.FullName 'bin/openocd.exe' } |
        Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } |
        Select-Object -First 1
}
if (!$openOcd -or !(Test-Path -LiteralPath $openOcd -PathType Leaf)) {
    throw 'Set STM32_OPENOCD to openocd.exe or add OpenOCD to PATH.'
}

$openOcdArgs = @(
    '-f', 'interface/stlink.cfg'
    '-c', 'if {[catch {transport select swd}]} {transport select dapdirect_swd}'
    '-f', 'target/stm32f1x.cfg'
    '-c', 'adapter speed 1000'
)
if ($ProbeSerial) {
    $openOcdArgs += '-c', "adapter serial $ProbeSerial"
}
$imageForTcl = $image.Replace('\', '/')
if ($imageForTcl -match '[{}]') { throw 'The firmware path must not contain curly braces.' }
$openOcdArgs += '-c', "program {$imageForTcl} verify reset exit"

if ($PSCmdlet.ShouldProcess($image, 'Program, verify and reset STM32F103ZET6 via ST-Link/SWD')) {
    & $openOcd @openOcdArgs
    if ($LASTEXITCODE -ne 0) { throw "OpenOCD failed (exit $LASTEXITCODE)." }
}
