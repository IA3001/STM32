[CmdletBinding()]
param(
    [ValidateRange(1, 65535)]
    [int]$Port = 8765,
    [switch]$Hardware,
    [string]$Dll,
    [ValidatePattern('^(?i:COM[0-9]+|auto)')]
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
    $npm = (Get-Command npm -CommandType Application -TotalCount 1).Source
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

$serveArgs = @('-E', ('"{0}"' -f $canScript.Replace('/', '\')), 'serve', '--port', $Port)
if ($Hardware) {
    if (!$Dll) { $Dll = $env:CAN_CONTROL_DLL }
    if (!$Dll -or !(Test-Path -LiteralPath $Dll -PathType Leaf)) {
        throw 'Hardware mode requires a ControlCAN.dll file in -Dll or CAN_CONTROL_DLL.'
    }
    $dllPath = (Resolve-Path -LiteralPath $Dll).ProviderPath
    $serveArgs += '--mode', 'hardware', '--dll', ('"{0}"' -f $dllPath)
}

$uv = Get-Command uv.exe -CommandType Application -TotalCount 1 -ErrorAction SilentlyContinue
if (!$uv) { throw 'Install uv and add it to PATH.' }
$python = & $uv.Source run --locked --project $canRoot python -E -c 'import sys; print(sys.executable)'
if ($LASTEXITCODE -ne 0 -or !$python) { throw 'uv could not prepare the CAN simulator Python environment.' }
if ($Hardware -and $VerifyPort -eq 'auto') {
    $probe = & $uv.Source run --locked --project $canRoot python -E (Join-Path $canRoot 'src/can_tool.py') find-port
    if ($LASTEXITCODE -ne 0 -or !$probe) {
        throw 'No STM32 heartbeat port found. Power on the board and check the serial connection.'
    }
    try { $detectedPort = ($probe | ConvertFrom-Json).port } catch {
        throw "Serial port auto-detection returned invalid JSON: $probe"
    }
    if (!$detectedPort -or $detectedPort -notmatch '^COM[0-9]+') {
        throw "No STM32 heartbeat port found: $probe"
    }
    Write-Host "Detected STM32 serial port: $detectedPort"
    $VerifyPort = $detectedPort
}
if ($Hardware -and $VerifyPort) { $serveArgs += '--verify-port', $VerifyPort }

$logDir = Join-Path $canRoot '.runtime'
$null = New-Item -ItemType Directory -Path $logDir -Force
$log = Join-Path $logDir "serve-$Port.log"
$outputLog = Join-Path $logDir "serve-$Port.stdout.log"
$server = Start-Process -FilePath $python -ArgumentList $serveArgs -WorkingDirectory $repo `
    -WindowStyle Hidden -RedirectStandardOutput $outputLog -RedirectStandardError $log -PassThru

$deadline = (Get-Date).AddSeconds(10)
while ((Get-Date) -lt $deadline -and !$server.HasExited) {
    try {
        $status = Invoke-RestMethod -Uri $statusUrl -TimeoutSec 1
    } catch {
        Start-Sleep -Milliseconds 150
        continue
    }
    $listener = Get-CanListener -Port $Port
    $service = Get-CanServiceProcess -Listener $listener -LauncherId $server.Id
    if ($service -and $status.virtual.mode -eq 'virtual' -and [bool]$status.hardware -eq [bool]$Hardware) {
        Write-Host "CAN simulator (PID $($service.Id)) at $url"
        return
    }
    Start-Sleep -Milliseconds 150
}

$listener = Get-CanListener -Port $Port
$service = Get-CanServiceProcess -Listener $listener -LauncherId $server.Id
if ($service) {
    Stop-Process -InputObject $service
    $null = $server.WaitForExit(1000)
}
if (!$server.HasExited) { Stop-Process -InputObject $server }
throw "CAN simulator failed to start. See $log."
