$canRoot = Split-Path -Parent $PSScriptRoot
$repo = Split-Path -Parent $canRoot
$canScript = Join-Path $PSScriptRoot 'can_tool.py'

function Get-CanListener {
    param([int]$Port)

    $WhatIfPreference = $false
    Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Where-Object { $_.LocalAddress -in '127.0.0.1', '0.0.0.0', '::' } |
        Select-Object -First 1
}

function Get-CanServiceProcess {
    param($Listener)

    $WhatIfPreference = $false
    if ($Listener.LocalAddress -ne '127.0.0.1') { return }
    $process = Get-Process -Id $Listener.OwningProcess -ErrorAction SilentlyContinue
    if (!$process -or $process.ProcessName -ne 'python') { return }

    $details = Get-CimInstance -ClassName Win32_Process -Filter "ProcessId=$($process.Id)"
    # Keep the start and stop scripts usable for servers launched before the move.
    $scriptPaths = @(
        [regex]::Escape($canScript)
        [regex]::Escape((Join-Path $canRoot 'can_tool.py'))
        'can-simulator[/\\](?:src[/\\])?can_tool\.py'
    ) -join '|'
    $scriptArgument = '(?:"(?:{0})"|(?:{0}))' -f $scriptPaths
    if ($details.CommandLine -match ('^\s*(?:"[^"]+"|\S+)\s+' + $scriptArgument + '\s+serve(?:\s|$)')) {
        $process
    }
}
