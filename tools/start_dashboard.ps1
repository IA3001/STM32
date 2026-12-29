[CmdletBinding()]
param(
    [switch]$NoBrowser,
    [switch]$ForceBuild
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$vueRoot = Join-Path $repoRoot '3-Vue'
$launcher = Join-Path $PSScriptRoot 'dashboard-launcher.mjs'
$node = (Get-Command node.exe -CommandType Application -TotalCount 1 -ErrorAction Stop).Source
$npm = (Get-Command npm -CommandType Application -TotalCount 1 -ErrorAction Stop).Source
if (!(Test-Path -LiteralPath $launcher -PathType Leaf)) { throw "找不到项目部署大屏启动器：$launcher" }
if (!(Test-Path -LiteralPath (Join-Path $vueRoot 'node_modules/.bin/vite.cmd') -PathType Leaf)) {
    Write-Host '正在安装 Vue 依赖…'
    & $npm --prefix $vueRoot ci
    if ($LASTEXITCODE -ne 0) { throw "安装 Vue 依赖失败（退出码 $LASTEXITCODE）。" }
}
$dashboardEntry = Join-Path $vueRoot 'dist/dashboard.html'
$inputs = @(
    (Join-Path $vueRoot 'src'),
    (Join-Path $vueRoot 'public'),
    (Join-Path $vueRoot 'package.json'),
    (Join-Path $vueRoot 'package-lock.json'),
    (Join-Path $vueRoot 'vite.config.ts'),
    (Join-Path $vueRoot 'tsconfig.json'),
    (Join-Path $vueRoot 'tsconfig.app.json')
)
$newestInput = Get-Date '2000-01-01'
foreach ($input in $inputs) {
    if (!(Test-Path -LiteralPath $input)) { continue }
    $item = Get-Item -LiteralPath $input
    if ($item.PSIsContainer) {
        $candidate = Get-ChildItem -LiteralPath $input -Recurse -File -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($candidate -and $candidate.LastWriteTime -gt $newestInput) { $newestInput = $candidate.LastWriteTime }
    } elseif ($item.LastWriteTime -gt $newestInput) {
        $newestInput = $item.LastWriteTime
    }
}
$needsBuild = $ForceBuild -or !(Test-Path -LiteralPath $dashboardEntry -PathType Leaf)
if (!$needsBuild) { $needsBuild = (Get-Item -LiteralPath $dashboardEntry).LastWriteTime -lt $newestInput }
if ($needsBuild) {
    Write-Host '网页源码有变化，正在构建项目部署大屏…'
    & $npm --prefix $vueRoot run build
    if ($LASTEXITCODE -ne 0) { throw "构建网页失败（退出码 $LASTEXITCODE）。" }
} else {
    Write-Host '网页产物有效，跳过构建，直接启动。需要重建时加 -ForceBuild。'
}
$launcherArgs = @($launcher)
if (!$NoBrowser) { $launcherArgs += '--open' }
if ($PSVersionTable.PSVersion.Major -ge 7) {
    $env:SMARTMINE_DASHBOARD_POWERSHELL = Join-Path $PSHOME 'pwsh.exe'
}
Write-Host '启动本地进程桥接器；管理页面端口由系统动态分配。'
& $node @launcherArgs
exit $LASTEXITCODE
