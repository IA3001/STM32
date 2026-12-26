$canRoot = Split-Path -Parent $PSScriptRoot
$repo = Split-Path -Parent (Split-Path -Parent $canRoot)
$canScript = Join-Path $PSScriptRoot 'can_tool.py'

function Get-CanListener {
    param([int]$Port)

    $WhatIfPreference = $false
    Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Where-Object { $_.LocalAddress -in '127.0.0.1', '0.0.0.0', '::' } |
        Select-Object -First 1
}

function Get-CanServiceProcess {
    param($Listener, [int]$LauncherId)

    $WhatIfPreference = $false
    if (!$Listener -or $Listener.LocalAddress -ne '127.0.0.1') { return }
    $process = Get-Process -Id $Listener.OwningProcess -ErrorAction SilentlyContinue
    if (!$process -or $process.ProcessName -ne 'python') { return }

    $details = Get-CimInstance -ClassName Win32_Process -Filter "ProcessId=$($process.Id)"
    # Windows 虚拟环境的 Python 启动器会派生实际监听端口的解释器进程。
    if ($LauncherId -and $process.Id -ne $LauncherId -and $details.ParentProcessId -ne $LauncherId) { return }

    # 兼容调整目录前启动的服务，让启停脚本仍能识别这些进程。
    $scriptPaths = @(
        [regex]::Escape($canScript)
        [regex]::Escape((Join-Path $repo 'can-simulator/src/can_tool.py'))
        [regex]::Escape((Join-Path $repo 'can-simulator/can_tool.py'))
        '(?:(?:1-STM32[/\\])?can-simulator[/\\](?:src[/\\])?|src[/\\])can_tool\.py'
    ) -join '|'
    $scriptArgument = '(?:"(?:{0})"|(?:{0}))' -f $scriptPaths
    if ($details.CommandLine -match ('^\s*(?:"[^"]+"|\S+)\s+(?:-E\s+)?' + $scriptArgument + '\s+serve(?:\s|$)')) {
        $process
    }
}
