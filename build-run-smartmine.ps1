[CmdletBinding()]
param(
    [string]$Stm32BuildDir = 'build',
    [string]$ProbeSerial,
    [string]$AndroidSerial,
    [string]$AndroidSdkDir,
    [ValidateSet('auto', 'mock', 'live')]
    [string]$TwinMode = 'auto',
    [switch]$ManagedDrive,
    [switch]$SkipFlash,
    [switch]$NoCameraPermission,
    [switch]$NoPause
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path -LiteralPath $PSScriptRoot).Path
$twinProcess = $null

function Invoke-CheckedScript {
    param(
        [string]$Label,
        [string]$ScriptPath,
        [hashtable]$Parameters = @{}
    )

    if (!(Test-Path -LiteralPath $ScriptPath -PathType Leaf)) {
        throw "$Label script not found: $ScriptPath"
    }
    Write-Host "==== $Label ===="
    & $ScriptPath @Parameters
    if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
        throw "$Label failed (exit $LASTEXITCODE)."
    }
}

function Wait-HttpHealth {
    param(
        [string]$Uri,
        [System.Diagnostics.Process]$Process,
        [int]$TimeoutSeconds = 30
    )

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        if ($Process.HasExited) {
            throw "孪生服务提前退出，查看日志：$twinLog"
        }
        try {
            $response = Invoke-WebRequest -Uri $Uri -UseBasicParsing -TimeoutSec 2
            if ($response.StatusCode -eq 200) {
                return
            }
        } catch {
            # 服务尚未完成启动，继续等待。
        }
        Start-Sleep -Milliseconds 250
    }
    throw "等待健康检查超时：$Uri。查看日志：$twinLog"
}

function Find-NpmCommand {
    foreach ($name in @('npm.cmd', 'npm.exe', 'npm')) {
        $command = Get-Command $name -CommandType Application -ErrorAction SilentlyContinue |
            Select-Object -First 1
        if ($command) { return $command.Source }
    }

    $nodeCommand = Get-Command node.exe -CommandType Application -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if ($nodeCommand) {
        $nodeDirectory = Split-Path -Parent $nodeCommand.Source
        foreach ($name in @('npm.cmd', 'npm.exe')) {
            $candidate = Join-Path $nodeDirectory $name
            if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
        }
    }
    return $null
}

try {
    Write-Host "主工作树：$repoRoot"
    Write-Host '固定端口：孪生服务 8000，大屏 5173。'

    Invoke-CheckedScript -Label '关闭旧项目进程和端口' -ScriptPath (Join-Path $repoRoot 'stop-smartmine.ps1') -Parameters @{ FailOnForeignListener = $true }

    $stm32Root = Join-Path $repoRoot '1-STM32'
    $stm32BuildPath = if ([System.IO.Path]::IsPathRooted($Stm32BuildDir)) {
        $Stm32BuildDir
    } else {
        Join-Path $stm32Root $Stm32BuildDir
    }
    $resolvedBuildPath = Resolve-Path -LiteralPath $stm32BuildPath -ErrorAction SilentlyContinue
    if ($resolvedBuildPath) { $stm32BuildPath = $resolvedBuildPath.Path }
    $stm32BuildParameters = @{ BuildDir = $stm32BuildPath }
    if ($ManagedDrive) { $stm32BuildParameters.ManagedDrive = $true }
    Invoke-CheckedScript -Label "构建 1-STM32（$stm32BuildPath）" -ScriptPath (Join-Path $stm32Root 'build.ps1') -Parameters $stm32BuildParameters

    if (!$SkipFlash) {
        $flashParameters = @{ BuildDir = $stm32BuildPath }
        if ($ProbeSerial) { $flashParameters.ProbeSerial = $ProbeSerial }
        Invoke-CheckedScript -Label '烧录并校验 1-STM32' -ScriptPath (Join-Path $stm32Root 'flash.ps1') -Parameters $flashParameters
    } else {
        Write-Warning '已跳过 STM32 烧录（-SkipFlash）。'
    }

    $androidRoot = Join-Path $repoRoot '2-HMI/android'
    $androidParameters = @{}
    if ($AndroidSerial) { $androidParameters.Serial = $AndroidSerial }
    if ($AndroidSdkDir) { $androidParameters.SdkDir = $AndroidSdkDir }
    if ($NoCameraPermission) { $androidParameters.NoCameraPermission = $true }
    Invoke-CheckedScript -Label '构建、安装并启动 2-HMI' -ScriptPath (Join-Path $androidRoot 'run.ps1') -Parameters $androidParameters

    $vueRoot = Join-Path $repoRoot '3-Vue'
    $npm = Find-NpmCommand
    if (!$npm) { throw '找不到 npm.cmd，无法构建 3-Vue。' }
    if (!(Test-Path -LiteralPath (Join-Path $vueRoot 'node_modules/.bin/vite.cmd') -PathType Leaf)) {
        Write-Host '3-Vue 依赖尚未安装，先执行 npm ci ...'
        Push-Location $vueRoot
        try {
            & $npm ci
            if ($LASTEXITCODE -ne 0) { throw "3-Vue npm ci failed (exit $LASTEXITCODE)." }
        } finally {
            Pop-Location
        }
    }
    Write-Host '==== 构建 3-Vue ===='
    Push-Location $vueRoot
    try {
        & $npm run build
        if ($LASTEXITCODE -ne 0) { throw "3-Vue build failed (exit $LASTEXITCODE)." }
    } finally {
        Pop-Location
    }

    $twinRoot = Join-Path $vueRoot 'twin-server'
    $uv = (Get-Command uv.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
    if (!$uv) { $uv = (Get-Command uv -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source }
    if (!$uv) { throw '找不到 uv，无法启动 3-Vue/twin-server。' }

    $runtimeDir = Join-Path $twinRoot '.runtime'
    $null = New-Item -ItemType Directory -Path $runtimeDir -Force
    $twinLog = Join-Path $runtimeDir 'twin-server-8000.log'
    $twinErrorLog = Join-Path $runtimeDir 'twin-server-8000.err.log'
    $twinArgs = @('run', '--locked', 'twin-server')
    $localConfig = Join-Path $twinRoot 'config.local.toml'
    if ($TwinMode -eq 'auto') {
        if (!(Test-Path -LiteralPath $localConfig -PathType Leaf)) {
            $twinArgs += @('--mode', 'mock')
            Write-Host '孪生服务模式：mock（未发现 config.local.toml）。'
        } else {
            Write-Host "孪生服务模式：读取本机配置 $localConfig"
        }
    } else {
        $twinArgs += @('--mode', $TwinMode)
        Write-Host "孪生服务模式：$TwinMode"
    }
    $twinArgs += @('--host', '127.0.0.1', '--port', '8000')
    Write-Host '==== 启动 3-Vue 孪生服务 ===='
    $twinProcess = Start-Process -FilePath $uv -ArgumentList $twinArgs -WorkingDirectory $twinRoot -WindowStyle Hidden -RedirectStandardOutput $twinLog -RedirectStandardError $twinErrorLog -PassThru
    Wait-HttpHealth -Uri 'http://127.0.0.1:8000/api/v1/health' -Process $twinProcess
    Write-Host "孪生服务已启动（PID $($twinProcess.Id)），日志：$twinLog"

    Invoke-CheckedScript -Label '启动 3-Vue 大屏' -ScriptPath (Join-Path $vueRoot 'start.ps1') -Parameters @{ Port = 5173 }

    Write-Host ''
    Write-Host '==== 全链路已启动 ===='
    Write-Host '1-STM32：已构建并烧录。'
    Write-Host '2-HMI：已构建、安装并启动。'
    $vueCert = Join-Path $vueRoot 'local-certs/localhost-cert.pem'
    $vueKey = Join-Path $vueRoot 'local-certs/localhost-key.pem'
    $vueScheme = if ((Test-Path -LiteralPath $vueCert -PathType Leaf) -and (Test-Path -LiteralPath $vueKey -PathType Leaf)) { 'https' } else { 'http' }
    Write-Host "3-Vue：孪生服务 http://127.0.0.1:8000，大屏 ${vueScheme}://127.0.0.1:5173。"
    Write-Host '服务会继续运行，检查完成后可执行 .\stop-smartmine.ps1。'

    if (!$NoPause) {
        [void](Read-Host '链路已停在检查点，按 Enter 结束脚本并保留服务运行')
    }
} catch {
    Write-Error $_
    try {
        & (Join-Path $repoRoot 'stop-smartmine.ps1')
    } catch {
        Write-Warning "失败后的清理未完全成功：$($_.Exception.Message)"
    }
    throw
}
