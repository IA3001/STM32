[CmdletBinding(SupportsShouldProcess)]
param(
    [switch]$FailOnForeignListener
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path -LiteralPath $PSScriptRoot).Path
$normalizedRoot = $repoRoot.ToLowerInvariant().Replace('/', '\').TrimEnd('\')

function Get-PortListeners {
    param([int]$Port)

    @(Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty OwningProcess -Unique)
}

function Get-ProcessRecord {
    param([int]$ProcessId)

    Get-CimInstance Win32_Process -Filter "ProcessId = $ProcessId" -ErrorAction SilentlyContinue |
        Select-Object -First 1
}

function Test-ProjectProcess {
    param(
        [int]$Port,
        [object]$ProcessRecord
    )

    if (!$ProcessRecord) { return $false }
    $text = (([string]$ProcessRecord.ExecutablePath) + ' ' + [string]$ProcessRecord.CommandLine).
        ToLowerInvariant().Replace('/', '\')

    if ($text.Contains($normalizedRoot)) { return $true }

    switch ($Port) {
        5173 { return $text -match '(?i)\b(vite|vite\.js)\b' }
        8000 { return $text -match '(?i)(twin-server|twin_server|uvicorn)' }
        8765 { return $text -match '(?i)(can[-_ ]?simulator|can_service|can.*server)' }
        default { return $false }
    }
}

function Invoke-ManagedStop {
    param(
        [string]$ScriptPath,
        [int]$Port
    )

    if (!(Test-Path -LiteralPath $ScriptPath -PathType Leaf)) { return }
    if ($WhatIfPreference) {
        & $ScriptPath -Port $Port -WhatIf
    } else {
        & $ScriptPath -Port $Port
    }
    if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
        throw "Stop script failed for port $Port (exit $LASTEXITCODE)."
    }
}

function Stop-ProjectListener {
    param([int]$Port)

    $pids = Get-PortListeners -Port $Port
    if (!$pids) {
        Write-Host "Port $Port is already free."
        return
    }

    foreach ($pidValue in $pids) {
        $record = Get-ProcessRecord -ProcessId $pidValue
        $description = if ($record) {
            "$($record.Name) PID $pidValue"
        } else {
            "PID $pidValue"
        }

        if (!(Test-ProjectProcess -Port $Port -ProcessRecord $record)) {
            $message = "Port $Port is occupied by a process outside this project: $description."
            if ($FailOnForeignListener) { throw $message }
            Write-Warning $message
            continue
        }

        if ($PSCmdlet.ShouldProcess($description, "Stop project listener on port $Port")) {
            Stop-Process -Id $pidValue -Force -ErrorAction Stop
            Write-Host "Stopped $description on port $Port."
        }
    }

    if ($WhatIfPreference) { return }

    $deadline = (Get-Date).AddSeconds(5)
    do {
        $remaining = Get-PortListeners -Port $Port
        if (!$remaining) { return }
        Start-Sleep -Milliseconds 150
    } while ((Get-Date) -lt $deadline)

    foreach ($pidValue in (Get-PortListeners -Port $Port)) {
        $record = Get-ProcessRecord -ProcessId $pidValue
        if (Test-ProjectProcess -Port $Port -ProcessRecord $record) {
            throw "Project listener on port $Port (PID $pidValue) did not stop in time."
        }
    }
}

$vuePort = 5173
$twinPort = 8000
$canPort = 8765
$httpsBenchPort = 18443

Write-Host "Stopping SmartMine services under $repoRoot ..."

# Use the module-owned stop scripts first so their launcher-specific checks run.
$vueListeners = Get-PortListeners -Port $vuePort
if ($vueListeners | Where-Object { Test-ProjectProcess -Port $vuePort -ProcessRecord (Get-ProcessRecord $_) }) {
    Invoke-ManagedStop -ScriptPath (Join-Path $repoRoot '3-Vue/STOP.ps1') -Port $vuePort
}

$canListeners = Get-PortListeners -Port $canPort
if ($canListeners | Where-Object { Test-ProjectProcess -Port $canPort -ProcessRecord (Get-ProcessRecord $_) }) {
    Invoke-ManagedStop -ScriptPath (Join-Path $repoRoot '1-STM32/can-simulator/STOP.ps1') -Port $canPort
}

# twin-server and the optional local HTTPS bench do not have a repository stop script.
Stop-ProjectListener -Port $twinPort
Stop-ProjectListener -Port $vuePort
Stop-ProjectListener -Port $canPort
Stop-ProjectListener -Port $httpsBenchPort

Write-Host 'SmartMine project ports are clear or belong to an explicitly reported foreign listener.'
