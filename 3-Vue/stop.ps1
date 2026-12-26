[CmdletBinding(SupportsShouldProcess)]
param(
    [ValidateRange(1, 65535)]
    [int]$Port = 5173
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'src/vite-service.ps1')
if (!$PSBoundParameters.ContainsKey('Port')) { $Port = Get-VitePort }

$listener = Get-ViteListener -Port $Port
if (!$listener) {
    Write-Host "Vue is not running on port $Port."
    return
}

$server = Get-ViteServiceProcess -Listener $listener
if (!$server) {
    throw "The listener on port $Port (PID $($listener.OwningProcess)) is not managed by this Vue launcher."
}

if ($PSCmdlet.ShouldProcess("Vue on port $Port (PID $($server.Id))", 'Stop')) {
    Stop-Process -InputObject $server
    if (!$server.WaitForExit(5000)) { throw "Vue PID $($server.Id) did not stop in time." }
    Write-Host "Vue stopped on port $Port."
}
