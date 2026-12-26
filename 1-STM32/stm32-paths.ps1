function Get-Stm32Paths {
    param([switch]$BenchCanAck, [string]$BuildDir)

    $source = $PSScriptRoot
    $repo = Split-Path -Parent $source
    $local = Join-Path $repo 'local'
    $defaultBuild = Join-Path $source $(if ($BenchCanAck) { 'build-bench' } else { 'build' })

    # Reuse the existing ASCII junction only if it points into this checkout.
    $parent = Split-Path -Parent $repo
    $junction = Get-Item -LiteralPath (Join-Path $parent 'experiment-firmware') -ErrorAction SilentlyContinue
    if ($junction -and $junction.LinkType -eq 'Junction' -and $junction.Target -eq $source) {
        $source = $junction.FullName
        $local = $parent
        $defaultBuild = Join-Path $local $(if ($BenchCanAck) { 'build-firmware-bench' } else { 'build-firmware' })
    }

    if ($BuildDir) {
        $defaultBuild = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($BuildDir)
    }

    @{
        Source = $source
        Build = $defaultBuild
        Toolchains = Join-Path $local 'toolchains'
    }
}
