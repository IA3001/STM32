[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter()]
    [Alias('ComPort')]
    [ValidatePattern('^COM\d+$')]
    [string]$Port,

    [Parameter()]
    [string]$Firmware,

    [Parameter()]
    [string]$ToolDirectory,

    [Parameter()]
    [string]$LogDirectory,

    [Parameter()]
    [ValidateRange(30, 3600)]
    [int]$TimeoutSeconds = 600
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($ToolDirectory)) {
    $ToolDirectory = Join-Path $PSScriptRoot '..\1-STM32\local\uni_hb_m_solution\image_demo\Hummingbird-M-Update-Tool'
}
if ([string]::IsNullOrWhiteSpace($LogDirectory)) {
    $LogDirectory = Join-Path $PSScriptRoot '..\1-STM32\artifacts\su03t-flash'
}

$resolvedFirmware = $null
$resolvedToolDirectory = $null
$tempDirectory = $null
$toolProcess = $null
$logPath = $null
$result = 'not-started'
$logLines = [System.Collections.Generic.List[string]]::new()

function Write-FlashLog {
    param([string]$Message)

    $line = "{0} {1}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss.fff'), $Message
    $logLines.Add($line)
    Write-Host $line
    if ($logPath) {
        $utf8 = New-Object System.Text.UTF8Encoding($false)
        [System.IO.File]::AppendAllText($logPath, $line + [Environment]::NewLine, $utf8)
    }
}

function Get-AvailablePorts {
    return @([System.IO.Ports.SerialPort]::GetPortNames() | Sort-Object {
        [int]($_ -replace '^COM', '')
    })
}

function Get-FileSha256 {
    param([string]$Path)

    $sha256 = [System.Security.Cryptography.SHA256]::Create()
    try {
        $stream = [System.IO.File]::OpenRead($Path)
        try {
            return ([System.BitConverter]::ToString($sha256.ComputeHash($stream))).Replace('-', '')
        } finally {
            $stream.Dispose()
        }
    } finally {
        $sha256.Dispose()
    }
}

function Get-WindowElement {
    param([System.Diagnostics.Process]$Process)

    Add-Type -AssemblyName UIAutomationClient
    Add-Type -AssemblyName UIAutomationTypes

    $root = [System.Windows.Automation.AutomationElement]::RootElement
    $condition = New-Object System.Windows.Automation.PropertyCondition(
        [System.Windows.Automation.AutomationElement]::ProcessIdProperty,
        $Process.Id
    )
    return $root.FindFirst([System.Windows.Automation.TreeScope]::Children, $condition)
}

function Find-DescendantByAutomationId {
    param(
        [System.Windows.Automation.AutomationElement]$Window,
        [string]$AutomationId
    )

    $condition = New-Object System.Windows.Automation.PropertyCondition(
        [System.Windows.Automation.AutomationElement]::AutomationIdProperty,
        $AutomationId
    )
    return $Window.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $condition)
}

function Find-PortElement {
    param(
        [System.Windows.Automation.AutomationElement]$Window,
        [string]$PortName
    )

    $condition = New-Object System.Windows.Automation.PropertyCondition(
        [System.Windows.Automation.AutomationElement]::ControlTypeProperty,
        [System.Windows.Automation.ControlType]::ListItem
    )
    $items = $Window.FindAll([System.Windows.Automation.TreeScope]::Descendants, $condition)
    foreach ($item in $items) {
        if ($item.Current.Name -match "(?i)^$([regex]::Escape($PortName))$") {
            return $item
        }
    }

    $all = $Window.FindAll(
        [System.Windows.Automation.TreeScope]::Descendants,
        [System.Windows.Automation.Condition]::TrueCondition
    )
    foreach ($element in $all) {
        if ($element.Current.Name -match "(?i)\b$([regex]::Escape($PortName))\b") {
            return $element
        }
    }

    return $null
}

function Get-WindowText {
    param([System.Windows.Automation.AutomationElement]$Window)

    $names = [System.Collections.Generic.List[string]]::new()
    if ($Window.Current.Name) {
        $names.Add($Window.Current.Name)
    }
    $all = $Window.FindAll(
        [System.Windows.Automation.TreeScope]::Descendants,
        [System.Windows.Automation.Condition]::TrueCondition
    )
    foreach ($element in $all) {
        if ($element.Current.Name) {
            $names.Add($element.Current.Name)
        }
    }
    return ($names -join ' | ')
}

try {
    if ([string]::IsNullOrWhiteSpace($Firmware)) {
        $currentDirectory = (Get-Location).Path
        $binCandidates = @(Get-ChildItem -LiteralPath $currentDirectory -Filter '*.bin' -File | Sort-Object Name)
        if ($binCandidates.Count -eq 0) {
            throw "当前目录没有 .bin 文件：$currentDirectory"
        }
        if ($binCandidates.Count -eq 1) {
            $Firmware = $binCandidates[0].FullName
            Write-Host "自动选择固件：$($binCandidates[0].Name)"
        } else {
            Write-Host '当前目录有多个 .bin 文件，请选择要烧录的产品固件。'
            for ($index = 0; $index -lt $binCandidates.Count; $index++) {
                Write-Host ("[{0}] {1}" -f ($index + 1), $binCandidates[$index].Name)
            }
            do {
                $selection = Read-Host '输入固件编号'
                $selectedIndex = 0
                $validSelection = [int]::TryParse($selection, [ref]$selectedIndex) -and
                    $selectedIndex -ge 1 -and $selectedIndex -le $binCandidates.Count
                if (-not $validSelection) {
                    Write-Host '编号无效，请重新输入。'
                }
            } while (-not $validSelection)
            $Firmware = $binCandidates[$selectedIndex - 1].FullName
        }
    }
    $resolvedFirmware = (Resolve-Path -LiteralPath $Firmware).Path
    $resolvedToolDirectory = (Resolve-Path -LiteralPath $ToolDirectory).Path
    $toolPath = Join-Path $resolvedToolDirectory 'UniOneUpdateTool.exe'
    $iniPath = Join-Path $resolvedToolDirectory 'unionedebug.ini'

    if (-not (Test-Path -LiteralPath $toolPath -PathType Leaf)) {
        throw "未找到官方升级工具：$toolPath"
    }
    if (-not (Test-Path -LiteralPath $iniPath -PathType Leaf)) {
        throw "未找到官方工具配置：$iniPath"
    }

    $firmwareName = [System.IO.Path]::GetFileName($resolvedFirmware)
    if ($firmwareName -notmatch '(?i)_update\.bin$') {
        throw "串口升级必须使用文件名以 _update.bin 结尾的固件，当前文件为：$firmwareName"
    }
    if ($firmwareName -match '(?i)^jx_su_03t_release\.bin$') {
        throw '检测到烧录器专用 release.bin。请改用 jx_su_03t_release_update.bin。'
    }
    if ($firmwareName -match '(?i)^jx_su_03t_release_update\.bin$') {
        throw '检测到厂家基础升级固件 jx_su_03t_release_update.bin。请先在智能公元平台发布产品版本并下载该版本固件，再把生成的固件路径传给 -Firmware。'
    }

    $firmwareInfo = Get-Item -LiteralPath $resolvedFirmware
    if ($firmwareInfo.Length -le 0) {
        throw "固件文件为空：$resolvedFirmware"
    }
    $firmwareHash = Get-FileSha256 -Path $resolvedFirmware

    # PowerShell unwraps a single pipeline result into a scalar string. Keep
    # the port collection as an array so the one-port path uses Count and [0]
    # consistently with the multi-port path.
    $availablePorts = @(Get-AvailablePorts)
    if ($WhatIfPreference -and [string]::IsNullOrWhiteSpace($Port)) {
        [System.IO.Directory]::CreateDirectory($LogDirectory) | Out-Null
        $logPath = Join-Path $LogDirectory ("su03t-flash-{0}.log" -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
        [System.IO.File]::WriteAllText($logPath, '', (New-Object System.Text.UTF8Encoding($false)))
        Write-FlashLog "固件：$resolvedFirmware"
        Write-FlashLog "大小：$($firmwareInfo.Length) bytes"
        Write-FlashLog "SHA-256：$firmwareHash"
        Write-FlashLog '端口：未指定（WhatIf）'
        Write-FlashLog "官方工具：$toolPath"
        Write-FlashLog 'WhatIf 预检查完成，未选择串口，未启动工具，未写入设备。'
        return
    }
    if ($availablePorts.Count -eq 0) {
        if ($WhatIfPreference) {
            [System.IO.Directory]::CreateDirectory($LogDirectory) | Out-Null
            $logPath = Join-Path $LogDirectory ("su03t-flash-{0}.log" -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
            [System.IO.File]::WriteAllText($logPath, '', (New-Object System.Text.UTF8Encoding($false)))
            Write-FlashLog "固件：$resolvedFirmware"
            Write-FlashLog "大小：$($firmwareInfo.Length) bytes"
            Write-FlashLog "SHA-256：$firmwareHash"
            Write-FlashLog "端口：未连接（WhatIf）"
            Write-FlashLog "官方工具：$toolPath"
            Write-FlashLog 'WhatIf 预检查完成，未检测到串口，未启动工具，未写入设备。'
            return
        }
        throw '没有检测到串口。请先连接 USB 转串口，再重试。'
    }
    if (-not $Port) {
        if ($availablePorts.Count -eq 1) {
            $Port = $availablePorts[0]
            Write-Host "只检测到一个串口，自动选择 $Port。"
        } else {
            Write-Host '检测到多个串口，请选择连接 SU-03T 的端口。'
            for ($index = 0; $index -lt $availablePorts.Count; $index++) {
                $portName = $availablePorts[$index]
                $pnpName = (Get-CimInstance Win32_PnPEntity -ErrorAction SilentlyContinue |
                    Where-Object { $_.Name -match "\($([regex]::Escape($portName))\)" } |
                    Select-Object -First 1 -ExpandProperty Name)
                if ($pnpName) {
                    Write-Host ("[{0}] {1} - {2}" -f ($index + 1), $portName, $pnpName)
                } else {
                    Write-Host ("[{0}] {1}" -f ($index + 1), $portName)
                }
            }
            do {
                $selection = Read-Host '输入端口编号'
                $selectedIndex = 0
                $validSelection = [int]::TryParse($selection, [ref]$selectedIndex) -and
                    $selectedIndex -ge 1 -and $selectedIndex -le $availablePorts.Count
                if (-not $validSelection) {
                    Write-Host '编号无效，请重新输入。'
                }
            } while (-not $validSelection)
            $Port = $availablePorts[$selectedIndex - 1]
        }
    }
    if ($availablePorts -notcontains $Port.ToUpperInvariant()) {
        throw "指定端口 $Port 当前不在系统串口列表中。当前端口：$($availablePorts -join ', ')"
    }
    $Port = $Port.ToUpperInvariant()
    $portNumber = [int]($Port -replace '^COM', '')

    [System.IO.Directory]::CreateDirectory($LogDirectory) | Out-Null
    $logPath = Join-Path $LogDirectory ("su03t-flash-{0}.log" -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
    [System.IO.File]::WriteAllText($logPath, '', (New-Object System.Text.UTF8Encoding($false)))

    Write-FlashLog "固件：$resolvedFirmware"
    Write-FlashLog "大小：$($firmwareInfo.Length) bytes"
    Write-FlashLog "SHA-256：$firmwareHash"
    Write-FlashLog "端口：$Port"
    Write-FlashLog "官方工具：$toolPath"

    if (-not $WhatIfPreference) {
        $pnp = Get-CimInstance Win32_PnPEntity -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match "\($([regex]::Escape($Port))\)" } |
            Select-Object -First 1
        if ($pnp) {
            Write-FlashLog "串口设备：$($pnp.Name)"
        }
    }

    if (-not $PSCmdlet.ShouldProcess("$Port / $firmwareName", '启动 SU-03T 官方 UART 升级')) {
        Write-FlashLog 'WhatIf 预检查完成，未启动工具，未写入设备。'
        return
    }

    $tempDirectory = Join-Path ([System.IO.Path]::GetTempPath()) ("su03t-update-{0}" -f [guid]::NewGuid())
    New-Item -ItemType Directory -Path $tempDirectory -Force | Out-Null
    Copy-Item -Path (Join-Path $resolvedToolDirectory '*') -Destination $tempDirectory -Recurse -Force
    Copy-Item -LiteralPath $resolvedFirmware -Destination (Join-Path $tempDirectory 'uni_app_release_update.bin') -Force

    $tempIniPath = Join-Path $tempDirectory 'unionedebug.ini'
    $iniText = Get-Content -LiteralPath $tempIniPath -Raw
    if ($iniText -match '(?m)^PORT=.*$') {
        $iniText = [regex]::Replace($iniText, '(?m)^PORT=.*$', "PORT=$portNumber")
    } else {
        $iniText += "`r`n[UARTOPTION]`r`nPORT=$portNumber`r`n"
    }
    Set-Content -LiteralPath $tempIniPath -Value $iniText -Encoding ASCII
    Write-FlashLog "临时工具目录：$tempDirectory"
    Write-FlashLog '已把固件放置为官方工具默认文件名 uni_app_release_update.bin。'

    $toolProcess = Start-Process -FilePath (Join-Path $tempDirectory 'UniOneUpdateTool.exe') `
        -WorkingDirectory $tempDirectory -PassThru
    Write-FlashLog "官方工具进程：$($toolProcess.Id)"

    $window = $null
    $deadline = (Get-Date).AddSeconds(30)
    while (-not $window -and (Get-Date) -lt $deadline) {
        Start-Sleep -Milliseconds 250
        $window = Get-WindowElement -Process $toolProcess
    }
    if (-not $window) {
        throw '官方工具窗口未在 30 秒内出现。'
    }

    $portElement = $null
    $deadline = (Get-Date).AddSeconds(30)
    while (-not $portElement -and (Get-Date) -lt $deadline) {
        $portElement = Find-PortElement -Window $window -PortName $Port
        if (-not $portElement) {
            Start-Sleep -Milliseconds 500
        }
    }

    $burnButton = Find-DescendantByAutomationId -Window $window -AutomationId '1030'
    if ($portElement) {
        $selectionPattern = $null
        try {
            $selectionPattern = $portElement.GetCurrentPattern(
                [System.Windows.Automation.SelectionItemPattern]::Pattern
            )
        } catch {
            $selectionPattern = $null
        }
        if ($selectionPattern) {
            $selectionPattern.Select()
        } elseif (-not $burnButton -or -not $burnButton.Current.IsEnabled) {
            throw "官方工具显示了 $Port，但该端口控件不支持自动选择。请在工具中手动选中端口后重新运行。"
        }
    } elseif (-not $burnButton -or -not $burnButton.Current.IsEnabled) {
        throw "官方工具未显示 $Port。请确认这是语音板 USB 串口，不要把 STM32 调试串口当成升级端口。"
    } else {
        Write-FlashLog "官方工具未暴露端口条目，但 PORT=$portNumber 已使烧录按钮可用，继续使用该端口。"
    }
    Write-FlashLog "已选中端口 $Port。"

    Write-Host '请确认语音板当前未上电，然后按 Enter 开始升级。按 Ctrl+C 可取消。'
    [void](Read-Host)

    $burnButton = Find-DescendantByAutomationId -Window $window -AutomationId '1030'
    if (-not $burnButton -or -not $burnButton.Current.IsEnabled) {
        throw '官方工具的“烧录”按钮不可用。请检查端口选择和固件文件。'
    }
    $invokePattern = $burnButton.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern)
    $invokePattern.Invoke()
    Write-FlashLog '已点击官方工具的“烧录”，现在可以给语音板上电。'

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $lastStatus = ''
    $result = 'timeout'
    while ((Get-Date) -lt $deadline) {
        if ($toolProcess.HasExited) {
            Write-FlashLog "官方工具已退出，退出码：$($toolProcess.ExitCode)"
            break
        }

        $statusText = Get-WindowText -Window $window
        if ($statusText -ne $lastStatus) {
            $lastStatus = $statusText
            if ($statusText -match '下载完成|烧录结束') {
                Write-FlashLog "官方工具状态：$statusText"
            }
        }

        if ($statusText -match '下载完成|烧录结束') {
            $result = 'success'
            Write-FlashLog '升级完成。'
            break
        }
        if ($statusText -match '通信失败|未发现设备|打开串口失败') {
            $result = 'failed'
            throw "官方工具报告升级失败：$statusText"
        }
        Start-Sleep -Milliseconds 500
    }

    if ($result -eq 'timeout') {
        throw "等待升级结果超过 $TimeoutSeconds 秒。保留官方工具窗口供现场检查。"
    }
    if ($result -eq 'success') {
        Write-FlashLog '结果：成功'
        if (-not $toolProcess.HasExited) {
            $toolProcess.CloseMainWindow() | Out-Null
        }
    }
}
catch {
    $result = 'failed'
    Write-FlashLog "结果：失败。$($_.Exception.Message)"
    throw
}
finally {
    if ($toolProcess -and $toolProcess.HasExited -eq $false -and $result -ne 'timeout') {
        $toolProcess.CloseMainWindow() | Out-Null
        Start-Sleep -Milliseconds 250
        if ($toolProcess.HasExited -eq $false) {
            Stop-Process -Id $toolProcess.Id -Force -ErrorAction SilentlyContinue
        }
    }
    if ($tempDirectory -and (Test-Path -LiteralPath $tempDirectory)) {
        Remove-Item -LiteralPath $tempDirectory -Recurse -Force -ErrorAction SilentlyContinue
    }
}
