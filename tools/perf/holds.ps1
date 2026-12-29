<#
.SYNOPSIS
列出 dev.toolbox 这一刻占着什么：传感器和间隔、麦克风、放音、相机、定位、唤醒锁、常亮、前台服务。

.DESCRIPTION
  .\tools\perf\holds.ps1 -Serial <序列号>
  .\tools\perf\holds.ps1 -Serial <序列号> -Wait 5     # 先给 5 秒去操作手机（返回、按 Home、锁屏），再看

用来查两件事：
- 离开一页以后放没放手：回到分类页等 3 秒再看，应该什么都没有。首页「工具」上面三格要读数，会占着它们用的传感器，间隔 66667 微秒。
- 后台录制时占了哪些：只该有在录的数据源、一个前台服务和唤醒锁 toolbox:recording。

只读，不改手机上任何东西。蓝牙扫描、NFC、Wi-Fi 各家系统写法不一样，这里不列，看 adb logcat 里 app 自己打的日志。

.PARAMETER Serial
设备序列号（adb devices 里的那一列）。必填，没有默认值。
.PARAMETER Wait
等几秒再看。
#>
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [double]$Wait = 0
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\PerfCommon.ps1"
$script:Adb = Find-Adb
Assert-DeviceConnected $Serial
if ($Wait -gt 0) { Write-Host "等 $Wait 秒，去操作手机。"; Start-Sleep -Milliseconds ([int]($Wait * 1000)) }

$app = "$(Invoke-Adb $Serial shell pidof $AppPackage)".Trim()
if (-not $app) { Write-Host "$AppPackage 没在运行，什么都没占。"; exit 0 }
$uid = (Invoke-Adb $Serial shell cmd package list packages -U $AppPackage | Select-String "^package:$([regex]::Escape($AppPackage)) uid:(\d+)" | Select-Object -First 1).Matches[0].Groups[1].Value

$held = New-Object System.Collections.Generic.List[object]
function Add-Held([string]$kind, [string]$what) { $held.Add([pscustomobject]@{ 占用 = $kind; 是什么 = $what }) }

# 传感器：每个连接一段，第一行写着是谁（按 uid 认，release 包的类名是混淆过的），后面几行是它开着的传感器。
# 要的间隔不在这一段里，从下面的登记历史找这颗传感器最近一次打开（新的在前）
$dump = @(Invoke-Adb $Serial shell dumpsys sensorservice)
$ours = $false
foreach ($line in $dump) {
    if ($line -match '^Connection Number') { $ours = $false; continue }
    if ($line -match '\| uid (\d+)') { $ours = ($Matches[1] -eq $uid); continue }
    if ($line -match '^Previous Registrations|^\d+ open direct') { break }
    if ($ours -and $line -match '^\s*(.+?)\s+(0x[0-9a-f]{8}) \|') {
        $name = $Matches[1]; $handle = $Matches[2]
        $opened = $dump | Select-String "\+ $handle pid=\s*\d+ uid=\s*$uid samplingPeriod=\s*(\d+)us" | Select-Object -First 1
        $period = if ($opened) { "，间隔 $($opened.Matches[0].Groups[1].Value) 微秒" } else { "" }
        Add-Held "传感器" "$name$period"
    }
}

# app 自己开的线程：在用麦克风、放音、分析相机画面时才有。名字最多 15 个字符
$threads = @(Invoke-Adb $Serial shell "cat /proc/$app/task/*/comm" | ForEach-Object { "$_".Trim() })
$known = [ordered]@{ "microphone" = "麦克风"; "audio-output" = "放音"; "camera-analysis" = "相机分析"; "usb-serial-read" = "USB 串口"; "metronome-vibra" = "节拍器振动" }
foreach ($name in $known.Keys) {
    $count = @($threads | Where-Object { $_ -eq $name }).Count
    if ($count) { Add-Held $known[$name] "线程 $name，$count 条" }
}

$active = $false
foreach ($line in (Invoke-Adb $Serial shell dumpsys media.camera)) {
    if ($line -match '^\s*Active Camera Clients') { $active = $true; continue }
    if (-not $active) { continue }
    if ($line -match '^\s*(\]|Allowed|== )') { break }
    if ($line -match [regex]::Escape($AppPackage) -and $line -match 'Camera ID: *([^,)]+)') { Add-Held "相机" "镜头 $($Matches[1])" }
}

# 带日期的行是历史，不算
Invoke-Adb $Serial shell dumpsys location | ForEach-Object {
    if ($_ -match "^\s+$uid/$([regex]::Escape($AppPackage))\S* .*?(Request\[.*)$" -and $_ -notmatch '^\s+\d\d-\d\d ') { Add-Held "定位" $Matches[1].Trim() }
}

Invoke-Adb $Serial shell dumpsys power | ForEach-Object {
    if ($_ -match "^\s+(\w+_WAKE_LOCK)\s+'([^']+)'" -and $_ -match "uid=$uid\b|WorkSource\{$uid\b") {
        $lock = [regex]::Match($_, "^\s+(\w+_WAKE_LOCK)\s+'([^']+)'")
        if ($lock.Groups[1].Value -match "SCREEN|FULL") { Add-Held "屏幕常亮" $lock.Groups[2].Value } else { Add-Held "唤醒锁" $lock.Groups[2].Value }
    }
}

Invoke-Adb $Serial shell dumpsys activity services $AppPackage | Select-String "ServiceRecord\{\S+ \S+ (\S+?)[ }]" | ForEach-Object {
    Add-Held "服务" ($_.Matches[0].Groups[1].Value -replace "^$([regex]::Escape($AppPackage))/", "")
}

Write-Host "$(Get-Date -Format 'HH:mm:ss') 进程 $app，uid $uid，$($threads.Count) 条线程"
if ($held.Count) { $held | Format-Table -AutoSize | Out-String -Width 200 | Write-Host } else { Write-Host "什么都没占。" }
