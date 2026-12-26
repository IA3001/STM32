[CmdletBinding()]
param(
    [ValidateRange(1, 65535)]
    [int]$Port = 8765,
    [switch]$Hardware,
    [string]$Dll,
    [ValidatePattern('^COM[0-9]+$')]
    [string]$VerifyPort,
    [switch]$Rebuild
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'src/can-service.ps1')
$url = "http://127.0.0.1:$Port/"
$statusUrl = "${url}api/can/status"

if (!$Hardware -and ($Dll -or $VerifyPort)) {
    throw '-Dll and -VerifyPort require -Hardware.'
}

$listener = Get-CanListener -Port $Port
if ($listener -and !(Get-CanServiceProcess -Listener $listener)) {
    throw "Port $Port is already in use (PID $($listener.OwningProcess)). Select another -Port."
}

$vueDir = Join-Path $repo '3-Vue'
if ($Rebuild -or !(Test-Path -LiteralPath (Join-Path $vueDir 'dist/can.html') -PathType Leaf)) {
    $npm = (Get-Command npm.cmd -CommandType Application -TotalCount 1).Source
    if (!(Test-Path -LiteralPath (Join-Path $vueDir 'node_modules/.bin/vite.cmd') -PathType Leaf)) {
        & $npm --prefix $vueDir ci
        if ($LASTEXITCODE -ne 0) { throw "Installing Vue dependencies failed (exit $LASTEXITCODE)." }
    }
    & $npm --prefix $vueDir run build
    if ($LASTEXITCODE -ne 0) { throw "Building the CAN dashboard failed (exit $LASTEXITCODE)." }
}

if ($listener) {
    $status = Invoke-RestMethod -Uri $statusUrl -TimeoutSec 2
    $modeChange = $PSBoundParameters.ContainsKey('Hardware') -and [bool]$status.hardware -ne [bool]$Hardware
    if ($modeChange -or $Dll -or $VerifyPort) {
        throw "The CAN simulator is already running at $url. Stop it before changing device settings."
    }
    Write-Host "CAN simulator is already running at $url"
    return
}

$python = (Get-Command python.exe -CommandType Application -TotalCount 1).Source
$serveArgs = @(('"{0}"' -f $canScript.Replace('/', '\')), 'serve', '--port', $Port)
if ($Hardware) {
    if (!$Dll) { $Dll = $env:CAN_CONTROL_DLL }
    if (!$Dll -or !(Test-Path -LiteralPath $Dll -PathType Leaf)) {
        throw 'Hardware mode requires a ControlCAN.dll file in -Dll or CAN_CONTROL_DLL.'
    }
    $dllPath = (Resolve-Path -LiteralPath $Dll).ProviderPath
    $serveArgs += '--mode', 'hardware', '--dll', ('"{0}"' -f $dllPath)
    if ($VerifyPort) { $serveArgs += '--verify-port', $VerifyPort }
}

$logDir = Join-Path $canRoot '.runtime'
$null = New-Item -ItemType Directory -Path $logDir -Force
$log = Join-Path $logDir "serve-$Port.log"
$server = Start-Process -FilePath $python -ArgumentList $serveArgs -WorkingDirectory $repo `
    -WindowStyle Hidden -RedirectStandardError $log -PassThru

$deadline = (Get-Date).AddSeconds(10)
while ((Get-Date) -lt $deadline -and !$server.HasExited) {
    try {
        $status = Invoke-RestMethod -Uri $statusUrl -TimeoutSec 1
    } catch {
        Start-Sleep -Milliseconds 150
        continue
    }
    if ($status.virtual.mode -eq 'virtual' -and [bool]$status.hardware -eq [bool]$Hardware -and
        (Get-CanListener -Port $Port).OwningProcess -eq $server.Id) {
        Write-Host "CAN simulator (PID $($server.Id)) at $url"
        return
    }
    Start-Sleep -Milliseconds 150
}

if (!$server.HasExited) { Stop-Process -InputObject $server }
throw "CAN simulator failed to start. See $log."
