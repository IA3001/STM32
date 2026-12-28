[CmdletBinding()]
param([switch]$NoBrowser)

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
Write-Host '正在构建项目部署大屏网页资源…'
& $npm --prefix $vueRoot run build
if ($LASTEXITCODE -ne 0) { throw "构建网页失败（退出码 $LASTEXITCODE）。" }
$launcherArgs = @($launcher)
if (!$NoBrowser) { $launcherArgs += '--open' }
Write-Host '启动本地进程桥接器；管理页面端口由系统动态分配。'
& $node @launcherArgs
exit $LASTEXITCODE
