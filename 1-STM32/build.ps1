[CmdletBinding()]
param(
    [switch]$SilentCan,
    [switch]$BenchCanAck,
    [string]$BuildDir
)

$ErrorActionPreference = 'Stop'
if ($BenchCanAck) { Write-Warning '-BenchCanAck is deprecated; the default build is already a normal CAN node.' }
. (Join-Path $PSScriptRoot 'stm32-paths.ps1')

$paths = Get-Stm32Paths -SilentCan:$SilentCan -BenchCanAck:$BenchCanAck -BuildDir $BuildDir
$cmake = (Get-Command cmake -CommandType Application -TotalCount 1).Source
$silent = if ($SilentCan) { 'ON' } else { 'OFF' }
$configure = @(
    '-S', $paths.Source, '-B', $paths.Build
    '-DCMAKE_BUILD_TYPE=MinSizeRel'
    "-DMINING_TRUCK_CAN_SILENT=$silent"
)

<# 已配置的构建目录会记录所用的生成器和编译器。 #>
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
    $candidates = @(
        (Join-Path $paths.Toolchains 'bin'),
        (Join-Path $paths.Toolchains 'arm-none-eabi/bin')
    )
    if (Test-Path -LiteralPath $paths.Toolchains -PathType Container) {
        $candidates += Get-ChildItem -LiteralPath $paths.Toolchains -Directory -ErrorAction SilentlyContinue |
            ForEach-Object { Join-Path $_.FullName 'bin' }
    }
    $toolchainBin = $candidates |
        Where-Object { Test-Path -LiteralPath (Join-Path $_ 'arm-none-eabi-gcc.exe') -PathType Leaf } |
        Select-Object -First 1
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

Write-Host "CAN silent mode: $silent"
foreach ($extension in 'elf', 'hex', 'map') {
    $artifact = Get-Item -LiteralPath (Join-Path $paths.Build "mining_truck.$extension")
    Write-Host $artifact.FullName
}
