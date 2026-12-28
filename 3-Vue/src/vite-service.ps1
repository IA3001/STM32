$vueRoot = Split-Path -Parent $PSScriptRoot
$viteScript = Join-Path $vueRoot 'node_modules\vite\bin\vite.js'

function Get-VitePort {
    $localEnv = Join-Path $vueRoot '.env.local'
    $value = $env:VUE_DEV_PORT
    if ($null -eq $value -and (Test-Path -LiteralPath $localEnv -PathType Leaf)) {
        $value = & node.exe -e 'process.loadEnvFile(process.argv[1]); console.log(process.env.VUE_DEV_PORT || 5173)' $localEnv
        if ($LASTEXITCODE -ne 0) { throw 'Cannot read .env.local.' }
    }
    if ([string]::IsNullOrWhiteSpace($value)) { return 5173 }

    $value = $value.Trim()
    $portNumber = 0
    if ($value -cnotmatch '^[0-9]+$' -or ![int]::TryParse($value, [ref]$portNumber) -or
        $portNumber -lt 1 -or $portNumber -gt 65535) {
        throw 'VUE_DEV_PORT must be a whole number from 1 to 65535.'
    }
    return $portNumber
}

function Get-ViteListener {
    param([int]$Port)
    Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Where-Object { $_.LocalAddress -in '127.0.0.1', '0.0.0.0', '::' } |
        Select-Object -First 1
}

function Get-ViteServiceProcess {
    param($Listener)
    if ($Listener.LocalAddress -ne '127.0.0.1') { return }
    $process = Get-Process -Id $Listener.OwningProcess -ErrorAction SilentlyContinue
    if (!$process -or $process.ProcessName -ne 'node') { return }

    $details = Get-CimInstance -ClassName Win32_Process -Filter "ProcessId=$($process.Id)"
    $scriptPath = [regex]::Escape($viteScript)
    $arguments = '\s+"?{0}"?\s+--host\s+127\.0\.0\.1\s+--port\s+{1}\s+--strictPort(?:\s+--bypass-lock)?\s*$' -f $scriptPath, $Listener.LocalPort
    if ($details.CommandLine -match $arguments) { $process }
}
