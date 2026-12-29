<#
.SYNOPSIS
量 dev.toolbox 占多少内存。给了 -Minutes 就隔一阵量一次，看它会不会越开越多。

.DESCRIPTION
  .\tools\perf\memory.ps1 -Serial <序列号>                         # 量一次
  .\tools\perf\memory.ps1 -Serial <序列号> -Minutes 60 -Every 5    # 停在要看的那一页，一小时里每 5 分钟量一次

看哪几列：
- Java 堆、原生堆：系统先让 app 回收一遍再数，是真正还在用的。涨没涨看这两列。
- 图形：画面和图层占的。退到后台会放掉一部分，前台只和前台比。
- PSS：进程一共占多少，含被压缩换出去的那部分。
- 界面：主界面有几个，应该一直是 1。
- 线程：反复进出同一页以后不该越来越多。

超过 20 分钟的，最后会丢掉前 10 分钟，把后面分成两半各取中位数。后一半比前一半多，再看「波动」：没超过波动就算平。
每量一次 app 都会停一下做回收，所以不要设得太密，也不要和测帧、测耗电同时做。

.PARAMETER Serial
设备序列号（adb devices 里的那一列）。必填，没有默认值。
.PARAMETER Minutes
一共量多少分钟。0 就只量一次。
.PARAMETER Every
隔几分钟量一次。
#>
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [double]$Minutes = 0,
    [double]$Every = 5
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\PerfCommon.ps1"
$script:Adb = Find-Adb
Assert-DeviceConnected $Serial
$utf8 = New-Object System.Text.UTF8Encoding($true)

# 取「标题: 数字」或者明细表里某一行的数。明细表最后三列是堆的大小、已用、空闲
function Get-Number([string]$text, [string]$pattern) {
    $m = [regex]::Match($text, $pattern, "Multiline")
    if ($m.Success) { return [long]$m.Groups[1].Value } else { return 0 }
}

function Measure-Memory {
    # 原生堆是在回收之前数的，所以量两遍，只要第二遍
    Invoke-Adb $Serial shell dumpsys meminfo $AppPackage | Out-Null
    Start-Sleep -Seconds 3
    $text = (Invoke-Adb $Serial shell dumpsys meminfo $AppPackage) -join "`n"
    if ($text -notmatch "MEMINFO in pid (\d+)") { throw "$AppPackage 没在运行。" }
    $app = $Matches[1]
    [pscustomobject]@{
        时刻 = Get-Date -Format "HH:mm:ss"
        分钟 = [Math]::Round($script:clock.Elapsed.TotalMinutes, 1)
        进程 = $app
        Java堆KB = Get-Number $text '^\s*Dalvik Heap .*?(\d+)\s+\d+\s*$'
        原生堆KB = Get-Number $text '^\s*Native Heap .*?(\d+)\s+\d+\s*$'
        图形KB = Get-Number $text '^\s*Graphics:\s+(\d+)'
        PSS_KB = (Get-Number $text 'TOTAL PSS:\s+(\d+)') + (Get-Number $text 'TOTAL SWAP PSS:\s+(\d+)')
        界面 = Get-Number $text 'Activities:\s+(\d+)'
        线程 = @(Invoke-Adb $Serial shell ls "/proc/$app/task").Count
    }
}

$script:clock = [Diagnostics.Stopwatch]::StartNew()
$rows = New-Object System.Collections.Generic.List[object]
while ($true) {
    $row = Measure-Memory
    $rows.Add($row)
    $row | Format-Table -AutoSize -HideTableHeaders:($rows.Count -gt 1) | Out-String -Width 160 | ForEach-Object { Write-Host $_.Trim("`r", "`n") }
    $next = $rows.Count * $Every
    if ($next -gt $Minutes) { break }
    $wait = $next * 60 - $script:clock.Elapsed.TotalSeconds
    if ($wait -gt 0) { Start-Sleep -Milliseconds ([int]($wait * 1000)) }
}
if ($rows.Count -eq 1) { return }

$outDir = Join-Path $RepoRoot "build\perf-results"
New-Item -ItemType Directory -Force $outDir | Out-Null
$csv = Join-Path $outDir "memory-$(Get-Date -Format 'yyyyMMdd-HHmmss').csv"
[IO.File]::WriteAllText($csv, (($rows | ConvertTo-Csv -NoTypeInformation) -join "`r`n"), $utf8)

function Get-Median($values) { $s = @($values | Sort-Object); return $s[[int][Math]::Floor(($s.Count - 1) / 2)] }
$kept = if ($Minutes -gt 20) { @($rows | Where-Object 分钟 -ge 10) } else { $rows.ToArray() }
if ($kept.Count -ge 4) {
    $half = [int][Math]::Floor($kept.Count / 2)
    foreach ($column in "Java堆KB", "原生堆KB", "图形KB", "PSS_KB") {
        $first = @($kept | Select-Object -First $half | ForEach-Object $column); $last = @($kept | Select-Object -Last $half | ForEach-Object $column)
        $spread = ($first | Measure-Object -Maximum).Maximum - ($first | Measure-Object -Minimum).Minimum
        Write-Host ("{0}：前一半 {1}，后一半 {2}，差 {3:+0;-0;0}；前一半自己的波动 {4}" -f $column, (Get-Median $first), (Get-Median $last), ((Get-Median $last) - (Get-Median $first)), $spread)
    }
}
if (@($rows | ForEach-Object 进程 | Select-Object -Unique).Count -gt 1) { Write-Warning "中途进程换过，前后不能比。" }
Write-Host "写到 $csv"
