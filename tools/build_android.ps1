[CmdletBinding()]
param(
    [string]$SdkDir
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\2-HMI\android')).Path
$gradlew = Join-Path $root 'gradlew.bat'
$apk = Join-Path $root 'app/build/outputs/apk/debug/app-debug.apk'

function Get-SdkCandidates([string]$explicit) {
    $candidates = @()
    if ($explicit) { $candidates += $explicit }
    $localProps = Join-Path $root 'local.properties'
    if (Test-Path -LiteralPath $localProps -PathType Leaf) {
        foreach ($line in Get-Content -LiteralPath $localProps) {
            if ($line -match '^\s*sdk\.dir\s*=\s*(.+?)\s*$') {
                $candidates += ($Matches[1] -replace '\\:', ':' -replace '\\\\', '\')
            }
        }
    }
    foreach ($key in 'ANDROID_HOME', 'ANDROID_SDK_ROOT') {
        $value = (Get-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue).Value
        if ($value) { $candidates += $value }
    }
    $adbCommand = Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($adbCommand) {
        $platformTools = Split-Path -Parent $adbCommand.Source
        if ((Split-Path -Leaf $platformTools) -eq 'platform-tools') {
            $candidates += (Split-Path -Parent $platformTools)
        }
    }
    if ($env:LOCALAPPDATA) { $candidates += (Join-Path $env:LOCALAPPDATA 'Android/Sdk') }
    return $candidates
}

function Find-AndroidSdk([string]$explicit) {
    foreach ($candidate in (Get-SdkCandidates $explicit)) {
        $path = $candidate.Trim()
        if (!$path) { continue }
        if (Test-Path -LiteralPath (Join-Path $path 'platform-tools/adb.exe') -PathType Leaf) {
            return (Resolve-Path -LiteralPath $path).Path
        }
    }
    return $null
}

if (!(Test-Path -LiteralPath $gradlew -PathType Leaf)) {
    throw "Gradle wrapper not found: $gradlew"
}

$sdk = Find-AndroidSdk $SdkDir
if (!$sdk) {
    throw 'Android SDK was not found. Set ANDROID_HOME/ANDROID_SDK_ROOT, configure sdk.dir in local.properties, or pass -SdkDir <path>.'
}
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
Write-Host "Android SDK: $sdk"

Push-Location $root
try {
    Write-Host 'Building Debug APK...'
    & cmd.exe /c ('"{0}" :app:assembleDebug' -f $gradlew)
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed (exit $LASTEXITCODE)." }
} finally {
    Pop-Location
}

if (!(Test-Path -LiteralPath $apk -PathType Leaf)) {
    throw "Debug APK was not produced: $apk"
}
Write-Host "APK: $apk"
