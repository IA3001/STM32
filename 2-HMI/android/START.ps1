[CmdletBinding()]
param(
    [string]$Serial,
    [string]$SdkDir,
    [ValidateRange(1, 65535)]
    [int]$TwinPort = 8000,
    [switch]$SkipBuild,
    [switch]$NoLaunch,
    [switch]$NoCameraPermission,
    [switch]$NoTwinReverse,
    [switch]$Stop,
    [switch]$Logcat
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$appId = 'com.miningtruck.experiment.hmi'
$activity = "$appId/$appId.MainActivity"
$apk = Join-Path $root 'app/build/outputs/apk/debug/app-debug.apk'
$gradlew = Join-Path $root 'gradlew.bat'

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
    if ($env:LOCALAPPDATA) {
        $candidates += (Join-Path $env:LOCALAPPDATA 'Android/Sdk')
    }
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

function Find-Adb([string]$sdk) {
    if ($sdk) {
        $candidate = Join-Path $sdk 'platform-tools/adb.exe'
        if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
    }
    $command = Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($command) { return $command.Source }
    throw 'adb.exe was not found. Set ANDROID_HOME or ANDROID_SDK_ROOT, configure sdk.dir in local.properties, pass -SdkDir, or add platform-tools to PATH.'
}

function Get-AndroidDevice([string]$adbPath, [string]$wantedSerial, [int]$waitSeconds) {
    $timer = [System.Diagnostics.Stopwatch]::StartNew()
    do {
        # ADB reports daemon startup on stderr even when device discovery succeeds.
        $lines = & $adbPath devices
        if ($LASTEXITCODE -ne 0) { throw "adb devices failed (exit $LASTEXITCODE)." }
        $devices = foreach ($line in $lines) {
            if ($line -match '^([^\s]+)\s+(device|unauthorized|offline|authorizing|recovery|sideload)\s*$') {
                [pscustomobject]@{ Serial = $Matches[1]; State = $Matches[2] }
            }
        }
        $ready = @($devices | Where-Object {
            $_.State -eq 'device' -and (!$wantedSerial -or $_.Serial -eq $wantedSerial)
        })
        if ($ready.Count -eq 1) { return $ready[0] }
        if ($ready.Count -gt 1) {
            throw "Multiple ready Android devices: $($ready.Serial -join ', '). Re-run with -Serial <serial> (START-ALL.ps1: -AndroidSerial <serial>)."
        }
        if ($timer.Elapsed.TotalSeconds -ge $waitSeconds) { break }
        Start-Sleep -Milliseconds 500
    } while ($true)

    if ($wantedSerial) {
        $matched = $devices | Where-Object { $_.Serial -eq $wantedSerial } | Select-Object -First 1
        if (!$matched) { throw "Device $wantedSerial was not found. Connected: $($devices.Serial -join ', ')" }
        throw "Device $wantedSerial is $($matched.State); unlock the tablet or accept the USB debugging prompt."
    }
    $states = $devices | ForEach-Object { "$($_.Serial) ($($_.State))" }
    if ($states) { throw "No ready Android device. Found: $($states -join ', '); unlock the tablet or accept USB debugging." }
    throw 'No Android device connected. Enable USB debugging and connect the tablet.'
}

$sdk = Find-AndroidSdk $SdkDir
if ($sdk) {
    $env:ANDROID_HOME = $sdk
    $env:ANDROID_SDK_ROOT = $sdk
    Write-Host "Android SDK: $sdk"
}
$adb = Find-Adb $sdk
Write-Host "adb: $adb"
$deploy = !$Stop -and !$Logcat
if ($deploy -and !$SkipBuild) {
    if (!$sdk) {
        throw 'Android SDK was not found. Set ANDROID_HOME/ANDROID_SDK_ROOT, configure sdk.dir in local.properties, or pass -SdkDir <path>.'
    }
    if (!(Test-Path -LiteralPath $gradlew -PathType Leaf)) { throw "Gradle wrapper not found: $gradlew" }
    Push-Location $root
    try {
        Write-Host 'Building Debug APK...'
        & cmd.exe /c ('"{0}" :app:assembleDebug' -f $gradlew)
        if ($LASTEXITCODE -ne 0) { throw "Gradle build failed (exit $LASTEXITCODE)." }
    } finally {
        Pop-Location
    }
}
$deviceWaitSeconds = 0
if ($deploy) {
    if (!(Test-Path -LiteralPath $apk -PathType Leaf)) {
        throw "Debug APK not found: $apk. Run without -SkipBuild or build the app first."
    }
    $apkInfo = Get-Item -LiteralPath $apk
    Write-Host "APK: $($apkInfo.FullName) ($($apkInfo.Length) bytes)"
    $deviceWaitSeconds = 5
}
$device = Get-AndroidDevice $adb $Serial $deviceWaitSeconds
$serial = $device.Serial
Write-Host "Device: $serial ($($device.State))"

if ($Stop) {
    Write-Host "Stopping $appId..."
    $stopResult = & $adb -s $serial shell am force-stop $appId 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0 -or $stopResult -match 'Error|Exception') {
        throw "App stop failed: $($stopResult.Trim())"
    }
    Write-Host 'Stopped.'
    exit 0
}

if ($Logcat) {
    Write-Host "Listening to logcat on $serial..."
    & $adb -s $serial logcat -v time
    if ($LASTEXITCODE -ne 0) {
        throw "adb logcat failed (exit $LASTEXITCODE)."
    }
    exit 0
}

$model = (& $adb -s $serial shell getprop ro.product.model 2>&1 | Out-String).Trim()
$release = (& $adb -s $serial shell getprop ro.build.version.release 2>&1 | Out-String).Trim()
Write-Host "Installing $apk to $model (Android $release)..."
$install = & $adb -s $serial install -r $apk 2>&1 | Out-String
$installOutput = $install.Trim()
if ($LASTEXITCODE -ne 0 -or $installOutput -notmatch 'Success') {
    throw "APK install failed (exit $LASTEXITCODE): $installOutput"
}
Write-Host "Installed: $installOutput"

if (!$NoTwinReverse) {
    $reverse = & $adb -s $serial reverse "tcp:$TwinPort" "tcp:$TwinPort" 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0 -or $reverse -match '(?i)error|exception') {
        throw "ADB reverse for Twin Server port $TwinPort failed: $($reverse.Trim())"
    }
    Write-Host "ADB reverse: tablet tcp:$TwinPort -> host tcp:$TwinPort"
}

if (!$NoCameraPermission) {
    $grant = & $adb -s $serial shell pm grant $appId android.permission.CAMERA 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0 -or $grant -match 'Error|Exception') {
        Write-Warning "Could not grant camera permission automatically: $($grant.Trim())"
    } else {
        Write-Host 'Camera permission granted.'
    }
}

if (!$NoLaunch) {
    Write-Host "Launching $activity..."
    $start = & $adb -s $serial shell am start -W -n $activity 2>&1 | Out-String
    $startExitCode = $LASTEXITCODE
    $startOutput = $start.Trim()
    if ($startExitCode -ne 0 -or $startOutput -match '(?i)Error|Exception|SecurityException') {
        throw "App launch failed (exit $startExitCode) for $activity`: $startOutput"
    }
    Write-Host "Launched: $startOutput"
} else {
    Write-Host 'Skipped launch (-NoLaunch).'
}
