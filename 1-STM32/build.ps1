[CmdletBinding()]
param(
    [switch]$BenchCanAck,
    [string]$BuildDir
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'stm32-paths.ps1')

$paths = Get-Stm32Paths -BenchCanAck:$BenchCanAck -BuildDir $BuildDir
$cmake = (Get-Command cmake -CommandType Application -TotalCount 1).Source
$ack = if ($BenchCanAck) { 'ON' } else { 'OFF' }
$configure = @(
    '-S', $paths.Source, '-B', $paths.Build
    '-DCMAKE_BUILD_TYPE=MinSizeRel'
    "-DMINING_TRUCK_BENCH_CAN_ACK=$ack"
)

# A configured build directory already records its generator and compiler.
if (!(Test-Path -LiteralPath (Join-Path $paths.Build 'CMakeCache.txt'))) {
    $configure += "-DCMAKE_TOOLCHAIN_FILE=$(Join-Path $paths.Source 'cmake/arm-none-eabi.cmake')"
    if (Get-Command ninja -CommandType Application -ErrorAction SilentlyContinue) {
        $configure += '-G', 'Ninja'
    } elseif (Get-Command mingw32-make -CommandType Application -ErrorAction SilentlyContinue) {
        $configure += '-G', 'MinGW Makefiles'
    } else {
        throw 'Install Ninja or MinGW Make and add it to PATH.'
    }
}

$toolchainBin = $env:STM32_TOOLCHAIN_BIN
if (!$toolchainBin) {
    $localBin = Join-Path $paths.Toolchains 'bin'
    if (Test-Path -LiteralPath (Join-Path $localBin 'arm-none-eabi-gcc.exe')) {
        $toolchainBin = $localBin
    }
}

$previousPath = $env:Path
try {
    if ($toolchainBin) {
        if (!(Test-Path -LiteralPath (Join-Path $toolchainBin 'arm-none-eabi-gcc.exe') -PathType Leaf)) {
            throw "Arm GCC was not found in $toolchainBin."
        }
        $env:Path = "$toolchainBin;$previousPath"
    }

    & $cmake @configure
    if ($LASTEXITCODE -ne 0) { throw "CMake configuration failed (exit $LASTEXITCODE)." }
    & $cmake --build $paths.Build --parallel
    if ($LASTEXITCODE -ne 0) { throw "Firmware build failed (exit $LASTEXITCODE)." }
} finally {
    $env:Path = $previousPath
}

Write-Host "Bench CAN ACK: $ack"
foreach ($extension in 'elf', 'hex', 'map') {
    $artifact = Get-Item -LiteralPath (Join-Path $paths.Build "mining_truck.$extension")
    Write-Host $artifact.FullName
}
