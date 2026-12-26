[CmdletBinding(SupportsShouldProcess)]
param(
    [ValidateRange(1, 65535)]
    [int]$Port = 8765
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'src/can-service.ps1')

$listener = Get-CanListener -Port $Port
if (!$listener) {
    Write-Host "No CAN simulator is listening on port $Port."
    return
}

$server = Get-CanServiceProcess -Listener $listener
if (!$server) {
    throw "The listener on port $Port (PID $($listener.OwningProcess)) is not the CAN simulator."
}

if ($PSCmdlet.ShouldProcess("CAN simulator on port $Port (PID $($server.Id))", 'Stop')) {
    Stop-Process -InputObject $server
    if (!$server.WaitForExit(5000)) { throw "CAN simulator PID $($server.Id) did not stop in time." }
    Write-Host "CAN simulator stopped on port $Port."
}
