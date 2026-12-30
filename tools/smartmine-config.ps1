[CmdletBinding()]
param(
    [string]$Serial,
    [string]$AdbPath,
    [string]$ConfigFile,
    [string]$Region,
    [string]$DomainName,
    [string]$IamUsername,
    [string]$OutputFile,
    [switch]$FromEnvironment,
    [switch]$NoPush,
    [switch]$NoBrowser
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$appId = 'com.miningtruck.experiment.hmi'
$remoteConfig = '/sdcard/Download/deployment.local.properties'
$iamUsersUrl = 'https://console.huaweicloud.com/iam/#/iam/users'
$apiCredentialUrl = 'https://console.huaweicloud.com/iam/#/mine/apiCredential'
$apiExplorerUrl = 'https://console.huaweicloud.com/apiexplorer/#/openapi/IAM/doc?api=KeystoneCreateUserTokenByPassword'
$tempFiles = New-Object System.Collections.Generic.List[string]

function Find-Adb {
    param([string]$ExplicitPath)
    if ($ExplicitPath -and (Test-Path -LiteralPath $ExplicitPath -PathType Leaf)) {
        return (Resolve-Path -LiteralPath $ExplicitPath).Path
    }
    foreach ($key in 'ANDROID_HOME', 'ANDROID_SDK_ROOT') {
        $sdk = (Get-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue).Value
        if ($sdk) {
            $candidate = Join-Path $sdk 'platform-tools/adb.exe'
            if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
        }
    }
    $command = Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if ($command) { return $command.Source }
    throw 'adb.exe not found. Set ANDROID_HOME/ANDROID_SDK_ROOT, pass -AdbPath, or add platform-tools to PATH.'
}

function Get-DeviceSerial {
    param([string]$Adb, [string]$Requested)
    $lines = & $Adb devices 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb devices failed: $lines" }
    $devices = @()
    foreach ($line in $lines) {
        if ($line -match '^([^\s]+)\s+(device|unauthorized|offline)$') {
            $devices += [pscustomobject]@{ Serial = $Matches[1]; State = $Matches[2] }
        }
    }
    if ($Requested) {
        $match = $devices | Where-Object Serial -eq $Requested | Select-Object -First 1
        if (!$match) { throw "Device $Requested was not found. Connected: $($devices.Serial -join ', ')" }
        if ($match.State -ne 'device') { throw "Device $Requested is $($match.State). Unlock it and accept USB debugging." }
        return $match.Serial
    }
    $ready = @($devices | Where-Object State -eq 'device')
    if ($ready.Count -eq 0) { throw 'No ready Android device. Connect and authorize the tablet first.' }
    if ($ready.Count -gt 1) { throw "Multiple devices connected: $($ready.Serial -join ', '). Re-run with -Serial." }
    return $ready[0].Serial
}

function Read-Secret([string]$Prompt) {
    $secure = Read-Host $Prompt -AsSecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
    }
}

function Read-PropertiesFile([string]$Path) {
    if (!(Test-Path -LiteralPath $Path -PathType Leaf)) { throw "Config file not found: $Path" }
    $result = @{}
    foreach ($line in Get-Content -LiteralPath $Path) {
        if ($line -match '^\s*([^#=][^=]*)=(.*)$') {
            $result[$Matches[1].Trim()] = $Matches[2]
        }
    }
    return $result
}

function Get-SubjectToken {
    param(
        [string]$IamRegion,
        [string]$ProjectId,
        [string]$Domain,
        [string]$Username
    )
    if (!$Domain) { $Domain = Read-Host 'Huawei Cloud account name (from IAM users/account page)' }
    if (!$Username) { $Username = Read-Host 'IAM username (from IAM users page)' }
    if (!$Domain -or !$Username) { throw 'Huawei Cloud account name and IAM username are required.' }

    if ($FromEnvironment -and $env:HUAWEI_IAM_PASSWORD) {
        $password = $env:HUAWEI_IAM_PASSWORD
    } else {
        $password = Read-Secret 'IAM password (for the IAM user)'
    }
    $body = @{
        auth = @{
            identity = @{
                methods = @('password')
                password = @{
                    user = @{
                        domain = @{ name = $Domain }
                        name = $Username
                        password = $password
                    }
                }
            }
            scope = @{ project = @{ id = $ProjectId } }
        }
    } | ConvertTo-Json -Depth 8

    try {
        $response = Invoke-WebRequest `
            -Method Post `
            -Uri "https://iam.$IamRegion.myhuaweicloud.com/v3/auth/tokens" `
            -ContentType 'application/json' `
            -Body $body
        $token = @($response.Headers['X-Subject-Token']) | Select-Object -First 1
        if (!$token) { throw 'IAM response did not contain X-Subject-Token.' }
        return [string]$token
    } catch {
        throw "Could not get IAM X-Subject-Token: $($_.Exception.Message)"
    } finally {
        $password = $null
        $body = $null
    }
}

function Read-TabletConfig([string]$Adb, [string]$DeviceSerial) {
    $temp = Join-Path $env:TEMP "smartmine-config-$([guid]::NewGuid().ToString('N')).xml"
    $tempFiles.Add($temp)
    & $Adb -s $DeviceSerial exec-out run-as $appId cat shared_prefs/smartmine_config.xml > $temp 2>$null
    if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath $temp -PathType Leaf)) {
        throw 'Could not read the app configuration. Import deployment.local.properties in the app once, or pass -ConfigFile.'
    }
    [xml]$xml = Get-Content -LiteralPath $temp -Raw
    $result = @{}
    foreach ($entry in $xml.map.string) {
        $result[$entry.name] = [string]$entry.InnerText
    }
    return $result
}

function Set-Property([hashtable]$Values, [string]$Key, [string]$Value) {
    $Values[$Key] = $Value
}

$adb = Find-Adb $AdbPath
$deviceSerial = Get-DeviceSerial $adb $Serial
Write-Host "Tablet: $deviceSerial"

try {
    if ($ConfigFile) {
        $values = Read-PropertiesFile (Resolve-Path -LiteralPath $ConfigFile).Path
        Write-Host 'Loaded existing local deployment config.'
    } else {
        $values = Read-TabletConfig $adb $deviceSerial
        Write-Host 'Loaded existing app configuration from tablet.'
    }

    if (!$Region) { $Region = $values['IOTDA_REGION'] }
    $projectId = $values['IOTDA_PROJECT_ID']
    if (!$Region -or !$projectId) {
        throw 'IOTDA_REGION and IOTDA_PROJECT_ID are required for automatic IAM login.'
    }

    Write-Host ''
    Write-Host 'Huawei Cloud pages for this step:' -ForegroundColor Cyan
    Write-Host "  1) IAM users:       $iamUsersUrl"
    Write-Host "  2) API credentials: $apiCredentialUrl"
    Write-Host "  3) API Explorer:    $apiExplorerUrl"
    if (!$NoBrowser) {
        foreach ($url in @($iamUsersUrl, $apiCredentialUrl, $apiExplorerUrl)) {
            try { Start-Process $url | Out-Null } catch { Write-Warning "Could not open browser: $url" }
        }
    }
    Write-Host ''
    Write-Host 'What to get from each page:' -ForegroundColor Yellow
    Write-Host '  IAM users: confirm the IAM username, password, and its IoTDA permissions.'
    Write-Host '  API credentials: confirm the Huawei Cloud account/region you are using; do not paste long-lived AK/SK here.'
    Write-Host '  API Explorer: reference only; this script calls the token API automatically, so you do not copy X-Subject-Token.'
    Write-Host ''
    Write-Host 'Getting IAM token and refreshing a 12-hour credential locally...'
    $tokenHeader = Get-SubjectToken -IamRegion $Region -ProjectId $projectId -Domain $DomainName -Username $IamUsername
    $body = @{
        auth = @{
            identity = @{
                methods = @('token')
                token = @{ duration_seconds = 43200 }
            }
        }
    } | ConvertTo-Json -Depth 5

    $uri = "https://iam.$Region.myhuaweicloud.com/v3.0/OS-CREDENTIAL/securitytokens"
    try {
        $credential = (Invoke-RestMethod -Method Post -Uri $uri `
            -Headers @{ 'X-Auth-Token' = $tokenHeader } `
            -ContentType 'application/json' -Body $body).credential
    } finally {
        $tokenHeader = $null
        $body = $null
    }
    if (!$credential.access -or !$credential.secret -or !$credential.securitytoken) {
        throw 'IAM did not return access, secret and securitytoken fields.'
    }

    Set-Property $values 'IOTDA_TEMP_AK' $credential.access
    Set-Property $values 'IOTDA_TEMP_SK' $credential.secret
    Set-Property $values 'IOTDA_SECURITY_TOKEN' $credential.securitytoken

    $keys = @(
        'IOTDA_APP_ENDPOINT', 'IOTDA_REGION', 'IOTDA_PROJECT_ID', 'IOTDA_INSTANCE_ID',
        'IOTDA_DEVICE_ID', 'IOTDA_TEMP_AK', 'IOTDA_TEMP_SK', 'IOTDA_SECURITY_TOKEN',
        'TWIN_SERVER_URL', 'TRUCK_ID'
    )
    if ($NoPush) {
        if (!$OutputFile) {
            $OutputFile = Join-Path $env:USERPROFILE 'deployment.refreshed.local.properties'
        }
        $configTemp = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputFile)
    } else {
        $configTemp = Join-Path $env:TEMP "deployment-$([guid]::NewGuid().ToString('N')).properties"
        $tempFiles.Add($configTemp)
    }
    $lines = foreach ($key in $keys) {
        if ($values.ContainsKey($key)) { "$key=$($values[$key])" }
    }
    [IO.File]::WriteAllLines($configTemp, $lines, [Text.UTF8Encoding]::new($false))

    $expires = ([DateTimeOffset]$credential.expires_at).ToLocalTime()
    Write-Host "New credentials expire at: $($expires.ToString('yyyy-MM-dd HH:mm:ss zzz'))"
    Write-Host 'Credentials were obtained locally and are not printed.'

    if (!$NoPush) {
        Write-Host 'Pushing refreshed config to tablet...'
        & $adb -s $deviceSerial push $configTemp $remoteConfig
        if ($LASTEXITCODE -ne 0) { throw 'adb push failed.' }
        Write-Host "Pushed: $remoteConfig"
        Write-Host 'On the tablet: 设置与连接 -> 导入配置 -> Download/deployment.local.properties'
    } else {
        Write-Host "Generated local config: $configTemp"
        Write-Host 'Skipped adb push (-NoPush).'
    }
} finally {
    foreach ($file in $tempFiles) {
        Remove-Item -LiteralPath $file -Force -ErrorAction SilentlyContinue
    }
}
