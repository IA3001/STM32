[CmdletBinding()]
param(
    [ValidateRange(1, 65535)]
    [int]$Port = 5173,

    [switch]$BypassLock
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'src/vite-service.ps1')
if (!$PSBoundParameters.ContainsKey('Port')) { $Port = Get-VitePort }
$url = "http://127.0.0.1:$Port/"

$listener = Get-ViteListener -Port $Port
if ($listener) {
    if (Get-ViteServiceProcess -Listener $listener) {
        Write-Host "Vue is already running at $url"
        return
    }
    throw "Port $Port is already in use (PID $($listener.OwningProcess)). Select another -Port."
}

$node = (Get-Command node.exe -CommandType Application -TotalCount 1).Source
if (!(Test-Path -LiteralPath $viteScript -PathType Leaf)) {
    $npm = (Get-Command npm.cmd -CommandType Application -TotalCount 1).Source
    & $npm --prefix $vueRoot ci
    if ($LASTEXITCODE -ne 0) { throw "Installing Vue dependencies failed (exit $LASTEXITCODE)." }
}

$logDir = Join-Path $vueRoot '.runtime'
$null = New-Item -ItemType Directory -Path $logDir -Force
$outputLog = Join-Path $logDir "vite-$Port.log"
$errorLog = Join-Path $logDir "vite-$Port.err.log"
$viteArguments = @(('"{0}"' -f $viteScript), '--host', '127.0.0.1', '--port', $Port, '--strictPort')
if ($BypassLock) { $viteArguments += '--bypass-lock' }
$launch = @{
    FilePath = $node
    ArgumentList = $viteArguments
    WorkingDirectory = $vueRoot
    WindowStyle = 'Hidden'
    RedirectStandardOutput = $outputLog
    RedirectStandardError = $errorLog
    PassThru = $true
}
$previousDevPort = $env:VUE_DEV_PORT
try {
    $env:VUE_DEV_PORT = "$Port"
    $server = Start-Process @launch
} finally {
    $env:VUE_DEV_PORT = $previousDevPort
}

$deadline = (Get-Date).AddSeconds(15)
while ((Get-Date) -lt $deadline -and !$server.HasExited) {
    try {
        $response = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 1
        $listener = Get-ViteListener -Port $Port
        $service = if ($listener) { Get-ViteServiceProcess -Listener $listener } else { $null }
        if ($response.StatusCode -eq 200 -and $service) {
            Write-Host "Vue is running at $url (PID $($service.Id))"
            return
        }
    } catch {
        # Vite 可能仍在启动。
    }
    Start-Sleep -Milliseconds 200
}

if (!$server.HasExited) { Stop-Process -InputObject $server }
throw "Vue failed to start. See $outputLog and $errorLog."
