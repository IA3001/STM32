[CmdletBinding()]
param(
    [ValidateRange(1, 65535)]
    [int]$Port = 5173,

    [switch]$BypassLock,

    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'src/vite-service.ps1')
if (!$PSBoundParameters.ContainsKey('Port')) { $Port = Get-VitePort }
$certPath = Join-Path $PSScriptRoot 'local-certs\localhost-cert.pem'
$keyPath = Join-Path $PSScriptRoot 'local-certs\localhost-key.pem'
$httpsEnabled = (Test-Path -LiteralPath $certPath -PathType Leaf) -and (Test-Path -LiteralPath $keyPath -PathType Leaf)
$scheme = if ($httpsEnabled) { 'https' } else { 'http' }
$url = "${scheme}://127.0.0.1:$Port/"

$listener = Get-ViteListener -Port $Port
if ($listener) {
    if (Get-ViteServiceProcess -Listener $listener) {
        Write-Host "Vue is already running at $url"
        return
    }
    throw "Port $Port is already in use (PID $($listener.OwningProcess)). Select another -Port."
}

$node = (Get-Command node.exe -CommandType Application -TotalCount 1).Source
$npm = (Get-Command npm.cmd -CommandType Application -TotalCount 1 -ErrorAction SilentlyContinue).Source
if (!$npm) { $npm = (Get-Command npm -CommandType Application -TotalCount 1 -ErrorAction Stop).Source }
if (!(Test-Path -LiteralPath $viteScript -PathType Leaf)) {
    & $npm --prefix $vueRoot ci
    if ($LASTEXITCODE -ne 0) { throw "Installing Vue dependencies failed (exit $LASTEXITCODE)." }
}
if (!$SkipBuild) {
    Write-Host 'Building Vue before start...'
    & $npm --prefix $vueRoot run build
    if ($LASTEXITCODE -ne 0) { throw "Building Vue failed (exit $LASTEXITCODE)." }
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
    if ($httpsEnabled) {
        $env:VITE_DEV_HTTPS_CERT = $certPath
        $env:VITE_DEV_HTTPS_KEY = $keyPath
    }
    $server = Start-Process @launch
} finally {
    $env:VUE_DEV_PORT = $previousDevPort
}

$deadline = (Get-Date).AddSeconds(15)
while ((Get-Date) -lt $deadline -and !$server.HasExited) {
    try {
        $request = @{ Uri = $url; UseBasicParsing = $true; TimeoutSec = 1 }
        if ($httpsEnabled) { $request.SkipCertificateCheck = $true }
        $response = Invoke-WebRequest @request
        $listener = Get-ViteListener -Port $Port
        $service = if ($listener) { Get-ViteServiceProcess -Listener $listener } else { $null }
        if ($response.StatusCode -eq 200 -and $service) {
            Write-Host "Vue is running at $url (PID $($service.Id))"
            return
        }
    } catch {
        # Vite 可能仍在启动。
    }
    Start-Sleep -Milliseconds 75
}

if (!$server.HasExited) { Stop-Process -InputObject $server }
throw "Vue failed to start. See $outputLog and $errorLog."
