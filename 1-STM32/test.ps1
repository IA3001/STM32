[CmdletBinding()]
param(
    [string]$BuildDir,
    [string]$Filter
)

$ErrorActionPreference = 'Stop'
$source = $PSScriptRoot
$tests = Join-Path $source 'tests'
if ($BuildDir) {
    $build = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($BuildDir)
} else {
    $build = Join-Path $source 'build-host'
}
$cmake = (Get-Command cmake -CommandType Application -TotalCount 1).Source
$ctest = (Get-Command ctest -CommandType Application -TotalCount 1).Source

<# 只需要电脑上的 C++ 编译器，不需要 Arm 工具链，也不联网下载任何依赖。 #>
if (!(Test-Path -LiteralPath (Join-Path $build 'CMakeCache.txt'))) {
    $configure = @('-S', $tests, '-B', $build)
    if (Get-Command ninja -CommandType Application -ErrorAction SilentlyContinue) {
        $configure += '-G', 'Ninja'
    } elseif (Get-Command mingw32-make -CommandType Application -ErrorAction SilentlyContinue) {
        $configure += '-G', 'MinGW Makefiles'
    } else {
        throw 'Install Ninja or MinGW Make and add it to PATH.'
    }
    & $cmake @configure
    if ($LASTEXITCODE -ne 0) { throw "Host test configuration failed (exit $LASTEXITCODE)." }
}

& $cmake --build $build --parallel
if ($LASTEXITCODE -ne 0) { throw "Host tests build failed (exit $LASTEXITCODE)." }

$test = @('--test-dir', $build, '--output-on-failure')
if ($Filter) { $test += '-R', $Filter }
& $ctest @test
if ($LASTEXITCODE -ne 0) { throw "Host tests failed (exit $LASTEXITCODE)." }
