<#
.SYNOPSIS
把每一页都打开一遍，量「打开时」和「停稳后」各用多少 CPU、每秒画几帧，离开后硬件放没放掉，存成 JSON，可以和上一次比。

.DESCRIPTION
先装好要测的包、解锁、停在首页，然后：
  .\tools\perf\walk-pages.ps1 -Serial <序列号>
  .\tools\perf\walk-pages.ps1 -Serial <序列号> -Compare build\perf-results\pages-<上一次>.json
脚本按界面上的文字找到每个分类、每一页的入口，一页一页点进去：打开 0.9 秒后取逐帧数据，再等停稳，量几秒，退回首页。
全部走一遍约 15 分钟。只点入口，不按页面里的按钮，不会发声、闪灯、震动。
每次点之前都看前台是不是这个 app。弹出系统更新提示、来电话、有人拿起来用，就停下来不再点。

看哪几个数：
- 停稳 CPU（毫秒/秒）：app 进程每秒占用多少毫秒的 CPU。1000 就是占满一个核。
- 帧/秒：app 每秒往屏幕上送几帧。没有东西在动的页面应该接近 0。
- 屏幕Hz：那几秒屏幕每秒刷新几次。有的手机放着不动会自己降下来，跟着屏幕动的页面（NFC 的圆环）帧数就差一倍。
  和上次不一样时会提醒，那几页要重量一遍再比。
- 打开 CPU（毫秒）：从点下去到停稳一共用了多少。
- 慢帧：打开那一段里超过 16.7 ms 才画完的帧数，和最慢的一帧。
- 离开 3 秒后还占着东西：退回分类页 3 秒后还开着的传感器、麦克风、相机、放音、常亮。应该一页都没有。

结果只在同一台手机、同样的编译方式下可比。测之前把 app 编译好：
  adb -s <序列号> shell cmd package compile -m speed -f dev.toolbox
手机放在桌上别动，亮度固定，插着电但别在快充。同一个包量两遍，相差一成以内才算稳。

.PARAMETER Serial
设备序列号（adb devices 里的那一列）。必填，没有默认值。
.PARAMETER Pages
只测这几页，写界面上的名字，例如 -Pages 加速度计,照度计。默认全测。
.PARAMETER Settle
打开后等几秒算停稳。随机数、骰子要写 40 以上：它们的传感器攒满数据才停。
.PARAMETER Window
停稳后量几秒。
.PARAMETER Pace
点一下以后等多久，按倍数算，默认 1。模拟器画得慢，写 3，不然页面还没展开完就点下一处，点了没反应。
.PARAMETER Compare
上一次的结果（JSON），逐页列出这次是上次的几分之几。
.PARAMETER Screenshots
每一页停稳后截一张图，和结果放在一起。
#>
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [string[]]$Pages,
    [double]$Settle = 2,
    [double]$Window = 6,
    [ValidateRange(1, 10)][int]$Pace = 1,
    [string]$Compare,
    [switch]$Screenshots
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\PerfCommon.ps1"
$script:Adb = Find-Adb
Assert-DeviceConnected $Serial
$invariant = [Globalization.CultureInfo]::InvariantCulture
$utf8 = New-Object System.Text.UTF8Encoding($false)
$remote = "/data/local/tmp/toolbox-walk"
# 从别的命令行传进来时，逗号隔开的几页会是一整串
if ($Pages) { $Pages = @($Pages | ForEach-Object { $_ -split "[,，]" } | ForEach-Object { $_.Trim() }) }

if (-not (Invoke-Adb $Serial shell pidof $AppPackage)) { throw "app 没在运行：先打开它，停在首页。" }
if ((Invoke-Adb $Serial shell dumpsys activity services $AppPackage) -match "RecordingService") { throw "正在后台录制，先停掉再测。" }

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$outDir = Join-Path $RepoRoot "build\perf-results\pages-$stamp"
New-Item -ItemType Directory -Force $outDir | Out-Null

# 当前界面上能点的块：里面第一行字 → 中心点。没有字的（返回、设置这些图标按钮）不要
function Get-Entries {
    $xml = Join-Path $outDir "ui.xml"
    Invoke-Adb $Serial shell uiautomator dump "$remote.xml" | Out-Null
    Invoke-Adb $Serial pull "$remote.xml" $xml | Out-Null
    $doc = New-Object System.Xml.XmlDocument
    $doc.LoadXml([IO.File]::ReadAllText($xml, $utf8))
    $found = [ordered]@{}
    foreach ($node in $doc.SelectNodes("//node[@clickable='true']")) {
        $label = $node.SelectSingleNode("descendant-or-self::node[@text!='']")
        if (-not $label -or $found.Contains($label.GetAttribute("text"))) { continue }
        if ($node.GetAttribute("bounds") -notmatch '\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]') { continue }
        $found[$label.GetAttribute("text")] = @([int](([int]$Matches[1] + [int]$Matches[3]) / 2), [int](([int]$Matches[2] + [int]$Matches[4]) / 2))
    }
    return $found
}

# 前台不是我们的 app 就不点，免得按到系统弹窗上的按钮
function Assert-InFront {
    $focus = @(Invoke-Adb $Serial shell dumpsys window | Select-String "mCurrentFocus")
    if (-not ($focus -match "$AppPackage/")) { throw "前面挡着别的窗口，没有往下点：$("$($focus | Select-Object -First 1)".Trim())。关掉它再重跑。" }
}

function Open-Home {
    foreach ($i in 1..3) { Invoke-Adb $Serial shell input keyevent KEYCODE_BACK | Out-Null; Start-Sleep -Milliseconds (500 * $Pace) }
    Invoke-Adb $Serial shell am start -n "$AppPackage/.MainActivity" | Out-Null
    Start-Sleep -Milliseconds (1500 * $Pace)
}

# ── 找到每一页的入口 ──
$categories = @("光学", "声学", "惯性", "定位", "射频", "综合", "设备本体")
Open-Home
$tiles = Get-Entries
$list = New-Object System.Collections.Generic.List[string]
foreach ($category in $categories) {
    if (-not $tiles.Contains($category)) { Write-Warning "首页上没找到「$category」，跳过。"; continue }
    $c = $tiles[$category]
    # 手机忙的时候会点了没反应。看到的还是首页那几个分类，就是没进去，再点一次
    foreach ($attempt in 1..3) {
        Assert-InFront
        Invoke-Adb $Serial shell input tap $c[0] $c[1] | Out-Null
        Start-Sleep -Milliseconds (1500 * $Pace)
        $entries = Get-Entries
        $inside = -not ($entries.Contains($categories[0]) -and $entries.Contains($categories[1]))
        if ($inside) { break }
    }
    if (-not $inside) { throw "点了三次都没进「$category」。看看手机卡没卡住，再重跑。" }
    foreach ($name in $entries.Keys) {
        if ($Pages -and $Pages -notcontains $name) { continue }
        $list.Add("$category/$name|$($c[0])|$($c[1])|$($entries[$name][0])|$($entries[$name][1])")
    }
    Open-Home
}
if ($list.Count -eq 0) { throw "一页都没找到。" }

$listFile = Join-Path $outDir "list.txt"
[IO.File]::WriteAllText($listFile, (($list -join "`n") + "`n"), $utf8)
Write-Host "共 $($list.Count) 页，大约要 $([Math]::Ceiling($list.Count * ($Settle + $Window + 1 + 7 * $Pace) / 60)) 分钟。测的时候不要碰手机。"

# ── 走一遍 ──
Invoke-Adb $Serial push (Join-Path $PSScriptRoot "walk-pages.sh") "$remote.sh" | Out-Null
Invoke-Adb $Serial push $listFile "$remote.txt" | Out-Null
$shot = if ($Screenshots) { "shot" } else { "noshot" }
$pidBefore = "$(Invoke-Adb $Serial shell pidof $AppPackage)".Trim()
Invoke-Adb $Serial shell sh "$remote.sh" "$remote.txt" $remote $Settle.ToString($invariant) $Window.ToString($invariant) $shot $Pace | Out-Null
$raw = Join-Path $outDir "raw"
New-Item -ItemType Directory -Force $raw | Out-Null
Invoke-Adb $Serial pull "$remote/." $raw | Out-Null
$stopped = Join-Path $raw "stopped"
if (Test-Path $stopped) { throw "走到第 $(@(Get-ChildItem $raw -Filter '*.t').Count) 页时前面挡着别的窗口，没有往下点：$([IO.File]::ReadAllText($stopped).Trim())。关掉它再重跑。" }
if (-not (Test-Path (Join-Path $raw "done"))) { throw "没走完，原始数据在 $raw。" }

# ── 算数 ──
# /proc/<进程>/task/*/stat：线程名和用掉的 CPU（10 ms 一格）
function Read-Threads([string]$file) {
    $threads = @{}
    foreach ($line in [IO.File]::ReadAllLines($file, $utf8)) {
        if ($line -match '^(\d+) \((.*)\) (.*)$') {
            $f = $Matches[3].Split(' ')
            $threads[$Matches[1]] = @(($Matches[2] -replace '[-#: ]*\d+$', ''), ([long]$f[11] + [long]$f[12]))
        }
    }
    return $threads
}

# gfxinfo framestats：每一帧从该开始到画完用了多少毫秒。列的位置各版本不一样，按表头找
function Read-Frames([string]$file) {
    $durations = New-Object System.Collections.Generic.List[double]
    $start = -1; $finish = -1; $flags = -1
    foreach ($line in [IO.File]::ReadAllLines($file, $utf8)) {
        $f = $line.Split(',')
        if ($f -contains "IntendedVsync" -and $f -contains "FrameCompleted") {
            $start = [Array]::IndexOf($f, "IntendedVsync"); $finish = [Array]::IndexOf($f, "FrameCompleted"); $flags = [Array]::IndexOf($f, "Flags")
        } elseif ($start -ge 0 -and $f.Count -gt $finish -and $f[$flags] -match '^\d+$') {
            if ($f[$flags] -ne "0") { continue }
            # 取数据时还没画完的帧，结束时间是空的或者乱写的，不算
            $ms = ([double]$f[$finish] - [double]$f[$start]) / 1e6
            if ($ms -gt 0 -and $ms -lt 10000) { $durations.Add($ms) }
        }
    }
    return , $durations
}

$rows = foreach ($t in Get-ChildItem $raw -Filter "*.t" | Sort-Object Name) {
    $base = $t.FullName.Substring(0, $t.FullName.Length - 2)
    $marks = @{}; $name = ""; $pidAfter = ""
    foreach ($line in [IO.File]::ReadAllLines($t.FullName, $utf8)) {
        $f = $line.Split(' ')
        if ($f[0] -eq "name") { $name = $line.Substring(5) }
        elseif ($f[0] -eq "end") { $pidAfter = $line.Substring(4).Trim() }
        elseif ($f.Count -eq 5) { $marks[$f[0]] = @([double]::Parse($f[1], $invariant), ([long]$f[3] + [long]$f[4]), $f[2]) }
    }
    if (-not $marks.ContainsKey("win1") -or -not $marks.ContainsKey("open0")) { Write-Warning "$name 没有数据"; continue }
    $seconds = $marks["win1"][0] - $marks["win0"][0]
    $before = Read-Threads "$base.th0"; $after = Read-Threads "$base.th1"
    $groups = @{}
    foreach ($id in $after.Keys) {
        $used = $after[$id][1]; if ($before.ContainsKey($id)) { $used -= $before[$id][1] }
        if ($used -gt 0) { $groups[$after[$id][0]] = [double]$groups[$after[$id][0]] + $used * 10 / $seconds }
    }
    $frames = 0; $layer = ""; $hz = 0
    foreach ($line in [IO.File]::ReadAllLines("$base.sf", $utf8)) {
        if ($line -match '^layerName *= *(.*)$') { $layer = $Matches[1] }
        elseif ($line -match '^totalFrames *= *(\d+)' -and $layer -like "*$AppPackage/*") { $frames += [int]$Matches[1] }
        elseif (-not $hz -and $line -match '^displayRefreshRate *= *(\d+)') { $hz = [int]$Matches[1] }
    }
    $left = @([IO.File]::ReadAllLines("$base.left", $utf8) | Where-Object { $_ } | Group-Object | ForEach-Object { "$($_.Name)×$($_.Count)" }) -join " "
    $opening = Read-Frames "$base.open"
    $slow = @($opening | Where-Object { $_ -gt 1000 / 60 }).Count
    $worst = if ($opening.Count) { ($opening | Measure-Object -Maximum).Maximum } else { 0 }
    [pscustomobject]@{
        page = $name
        cpu = [Math]::Round(($marks["win1"][1] - $marks["win0"][1]) * 10 / $seconds, 1)
        fps = [Math]::Round($frames / $seconds, 1)
        hz = $hz
        open = [int](($marks["win0"][1] - $marks["open0"][1]) * 10)
        openFrames = $opening.Count
        slowFrames = $slow
        worstFrame = [Math]::Round($worst, 1)
        sensors = [IO.File]::ReadAllLines("$base.sens", $utf8).Count
        left = $left
        threads = (($groups.GetEnumerator() | Sort-Object Value -Descending | Select-Object -First 4 | ForEach-Object { "$($_.Key)=$([Math]::Round($_.Value))" }) -join " ")
        restarted = ($pidAfter -ne $marks["open0"][2])
    }
}

$package = Invoke-Adb $Serial shell dumpsys package $AppPackage
# 有的手机不写编译状态，这一项就空着
$status = $package | Select-String "status=(\S+?)\]" | Select-Object -First 1
$compiled = if ($status) { $status.Matches[0].Groups[1].Value } else { "" }
$result = [pscustomobject]@{
    version = (($package | Select-String "versionName=(\S+)" | Select-Object -First 1).Matches[0].Groups[1].Value)
    android = "$(Invoke-Adb $Serial shell getprop ro.build.version.release)".Trim()
    compiled = $compiled
    time = $stamp; settle = $Settle; window = $Window; pages = @($rows)
}
$json = Join-Path $RepoRoot "build\perf-results\pages-$stamp.json"
[IO.File]::WriteAllText($json, ($result | ConvertTo-Json -Depth 5), $utf8)

$old = @{}
if ($Compare) { foreach ($p in ([IO.File]::ReadAllText((Resolve-Path $Compare).Path, $utf8) | ConvertFrom-Json).pages) { $old[$p.page] = $p } }
$rows | Sort-Object cpu -Descending | ForEach-Object {
    $line = [ordered]@{ 页面 = $_.page; "停稳CPU" = $_.cpu; "帧/秒" = $_.fps; "屏幕Hz" = $_.hz; "打开CPU" = $_.open; 慢帧 = $_.slowFrames; 最慢ms = $_.worstFrame; 传感器 = $_.sensors }
    if ($old.Count) {
        $o = $old[$_.page]
        $line["上次停稳"] = if ($o) { $o.cpu } else { "" }
        $line["这次/上次"] = if ($o -and $o.cpu -ge 5) { ($_.cpu / $o.cpu).ToString("0%", $invariant) } else { "" }
        $line["上次打开"] = if ($o) { $o.open } else { "" }
    }
    $line["线程"] = $_.threads
    [pscustomobject]$line
} | Format-Table -Property * -AutoSize | Out-String -Width 220 | Write-Host
Write-Host "合计：停稳 $([Math]::Round(($rows | Measure-Object cpu -Sum).Sum)) 毫秒/秒，打开 $(($rows | Measure-Object open -Sum).Sum) 毫秒。写到 $json"
$otherRate = @($rows | Where-Object { $o = $old[$_.page]; $o -and $o.hz -and $_.hz -and $o.hz -ne $_.hz } | ForEach-Object { "$($_.page)（$($old[$_.page].hz) → $($_.hz)）" })
if ($otherRate.Count) { Write-Warning "这几页和上次的屏幕刷新率不一样，不能直接比：$($otherRate -join '、')。" }
$missed = @($rows | Where-Object { $_.openFrames -eq 0 } | ForEach-Object page)
if ($missed.Count) { Write-Warning "这几页点了没打开，数字不算：$($missed -join '、')。手机卡的时候会这样，加 -Pace 3 再跑一遍。" }
$holding = @($rows | Where-Object left | ForEach-Object { "$($_.page)（$($_.left)）" })
if ($holding.Count) { Write-Warning "离开 3 秒后还占着东西：$($holding -join '、')" } else { Write-Host "离开 3 秒后，每一页都放干净了。" }
$total = @($rows).Count
if ($total -ge 6 -and $holding.Count -gt $total / 3) { Write-Warning "差不多每页都占着，多半是页面还没展开完就点了下一处，量到了别的页。加 -Pace 3 再跑一遍。" }
$dead = @($rows | Where-Object restarted | ForEach-Object page)
if ($dead.Count) { Write-Warning "这几页测着测着进程没了：$($dead -join '、')。看 adb -s $Serial logcat -b crash -d" }
Invoke-Adb $Serial shell rm -rf $remote "$remote.sh" "$remote.txt" "$remote.xml" | Out-Null
