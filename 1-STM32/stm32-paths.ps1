function Get-Stm32Paths {
    param([switch]$SilentCan, [switch]$BenchCanAck, [string]$BuildDir)

    $source = $PSScriptRoot
    $toolchains = Join-Path $source 'toolchains'
    $defaultBuild = Join-Path $source $(if ($SilentCan) { 'build-silent' } else { 'build' })

    <# 兼容已有的本机工具链安装位置。 #>
    if (!(Test-Path -LiteralPath $toolchains -PathType Container)) {
        $repo = Split-Path -Parent $source
        $toolchains = Join-Path $repo 'local/toolchains'
        $parent = Split-Path -Parent $repo
        if ($parent -and (Split-Path -Leaf $parent) -eq 'local' -and
            !(Test-Path -LiteralPath $toolchains -PathType Container)) {
            $toolchains = Join-Path $parent 'toolchains'
        }
    }

    if ($BuildDir) {
        $defaultBuild = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($BuildDir)
    }

    @{
        Source = $source
        Build = $defaultBuild
        Toolchains = $toolchains
    }
}
