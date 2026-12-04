<#
.SYNOPSIS
手动操作时看帧数据：reset 清空 dev.toolbox 的帧统计，在手机上做一遍要看的动作，dump 打印这段时间的统计。

.DESCRIPTION
  .\tools\perf\frames.ps1 -Serial <序列号> -Action reset
  （在手机上做一遍要看的动作，例如打开水平仪再返回）
  .\tools\perf\frames.ps1 -Serial <序列号> -Action dump

数据来自系统的 dumpsys gfxinfo dev.toolbox（系统按每一帧的实际渲染时间统计，任何包都能看，debug 包本身慢，看 profile 包）。
只读、清空系统的帧统计，不改设备上任何设置。

.PARAMETER Serial
设备序列号（adb devices 里的那一列）。必填，没有默认值。
.PARAMETER Action
reset：清空统计；dump：打印 reset 以来的总帧数、卡顿帧数和比例、P50 / P90 / P95 / P99。
#>
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [Parameter(Mandatory = $true)][ValidateSet("reset", "dump")][string]$Action
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\PerfCommon.ps1"
$script:Adb = Find-Adb
Assert-DeviceConnected $Serial

if ($Action -eq "reset") {
    Invoke-Adb $Serial shell dumpsys gfxinfo $AppPackage reset | Out-Null
    Write-Host "已清空 $AppPackage 的帧统计。在手机上操作，然后 -Action dump。"
    exit 0
}

$text = (Invoke-Adb $Serial shell dumpsys gfxinfo $AppPackage) -join "`n"
if ($text -notmatch "Total frames rendered") {
    throw "dumpsys gfxinfo 里没有 $AppPackage 的统计（应用没在运行？）。"
}

# 只取第一段（应用整体的统计；后面还有各个窗口、各个 View 层级的明细）
function Get-First([string]$pattern) {
    $m = [regex]::Match($text, $pattern)
    if ($m.Success) { return $m.Groups[1].Value } else { return "—" }
}
$total = Get-First "Total frames rendered:\s*(\d+)"
$janky = Get-First "Janky frames:\s*(\d+)"
$jankyPercent = Get-First "Janky frames:\s*\d+\s*\(([\d.]+)%\)"
$legacyJanky = Get-First "Janky frames \(legacy\):\s*(\d+)"
$p50 = Get-First "50th percentile:\s*(\d+)ms"
$p90 = Get-First "90th percentile:\s*(\d+)ms"
$p95 = Get-First "95th percentile:\s*(\d+)ms"
$p99 = Get-First "99th percentile:\s*(\d+)ms"
$missedVsync = Get-First "Number Missed Vsync:\s*(\d+)"
$slowUi = Get-First "Number Slow UI thread:\s*(\d+)"
$slowDraw = Get-First "Number Slow issue draw commands:\s*(\d+)"

Write-Host "$AppPackage（$Serial）reset 以来："
Write-Host ("  总帧数        {0}" -f $total)
Write-Host ("  卡顿帧        {0}（{1}%）  旧算法：{2}" -f $janky, $jankyPercent, $legacyJanky)
Write-Host ("  帧耗时        P50 {0} ms · P90 {1} ms · P95 {2} ms · P99 {3} ms" -f $p50, $p90, $p95, $p99)
Write-Host ("  原因          错过 vsync {0} · UI 线程慢 {1} · 提交绘制慢 {2}" -f $missedVsync, $slowUi, $slowDraw)
Write-Host "卡顿帧按系统的判定（这一帧没赶上显示的截止时间）；百分位是整帧的耗时，粒度 1 ms。"
