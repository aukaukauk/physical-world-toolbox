# 把 Macrobenchmark 的结果 JSON 打印成一张表。由 run-benchmark.ps1 dot-source；也可以单独看一份旧结果：
#   . .\tools\perf\BenchmarkReport.ps1; Show-BenchmarkReport -Path build\perf-results\<文件>.json [-Compare <另一份>.json]
#
# 用到的 JSON 字段（Macrobenchmark 的输出格式）：
#   benchmarks[].name                                   例如 openTools[BaselineProfile]
#   benchmarks[].sampledMetrics.frameDurationCpuMs      每帧 CPU 耗时（UI 线程 + RenderThread），P50/P90/P95/P99 和每次迭代的原始值 runs
#   benchmarks[].sampledMetrics.frameOverrunMs          每帧超出截止时间多少（API 31+；> 0 就是用户看得到的掉帧）
#   benchmarks[].metrics.frameCount                     每次迭代的帧数
#   benchmarks[].metrics.timeToInitialDisplayMs         冷启动到第一帧（只有 startup）

function Get-Prop($obj, [string]$name) {
    if ($null -eq $obj) { return $null }
    $p = $obj.PSObject.Properties[$name]
    if ($p) { return $p.Value } else { return $null }
}

function Format-Ms($value) {
    if ($null -eq $value) { return "—" }
    return ("{0:0.0}" -f [double]$value)
}

function Read-BenchmarkRows([string]$Path) {
    $json = [IO.File]::ReadAllText((Resolve-Path $Path).Path) | ConvertFrom-Json
    foreach ($b in $json.benchmarks) {
        $name = "$($b.name)"
        $path = $name; $mode = ""
        if ($name -match '^(.+?)\[(.+)\]$') { $path = $Matches[1]; $mode = $Matches[2] }
        $cpu = Get-Prop $b.sampledMetrics "frameDurationCpuMs"
        $over = Get-Prop $b.sampledMetrics "frameOverrunMs"
        $frames = Get-Prop $b.metrics "frameCount"
        $ttid = Get-Prop $b.metrics "timeToInitialDisplayMs"

        # 超时帧：所有迭代里 frameOverrunMs > 0 的帧
        $total = 0; $late = 0
        if ($over -and $over.runs) {
            foreach ($run in $over.runs) { foreach ($v in $run) { $total++; if ([double]$v -gt 0) { $late++ } } }
        }
        [pscustomobject]@{
            Key        = "$path|$mode"
            Path       = $path
            Mode       = $mode
            Frames     = if ($frames) { [int][Math]::Round([double]$frames.median) } else { $null }
            CpuP50     = Get-Prop $cpu "P50"
            CpuP90     = Get-Prop $cpu "P90"
            CpuP99     = Get-Prop $cpu "P99"
            OverP50    = Get-Prop $over "P50"
            OverP90    = Get-Prop $over "P90"
            OverP99    = Get-Prop $over "P99"
            Late       = $late
            LateTotal  = $total
            TtidMedian = if ($ttid) { $ttid.median } else { $null }
        }
    }
}

function Show-BenchmarkReport {
    param([Parameter(Mandatory = $true)][string]$Path, [string]$Compare)
    $rows = @(Read-BenchmarkRows $Path | Sort-Object Path, Mode)
    $before = @{}
    if ($Compare) { foreach ($r in Read-BenchmarkRows $Compare) { $before[$r.Key] = $r } }

    $table = foreach ($r in $rows) {
        $o = [ordered]@{
            "路径"           = $r.Path
            "编译模式"       = $r.Mode
            "帧数"           = if ($null -ne $r.Frames) { $r.Frames } else { "—" }
            "CPU P50"        = Format-Ms $r.CpuP50
            "CPU P90"        = Format-Ms $r.CpuP90
            "CPU P99"        = Format-Ms $r.CpuP99
            "超时 P50"       = Format-Ms $r.OverP50
            "超时 P90"       = Format-Ms $r.OverP90
            "超时 P99"       = Format-Ms $r.OverP99
            "超时帧"         = if ($r.LateTotal -gt 0) { "{0}/{1} ({2:0.0}%)" -f $r.Late, $r.LateTotal, (100.0 * $r.Late / $r.LateTotal) } else { "—" }
            "冷启动 TTID"    = Format-Ms $r.TtidMedian
        }
        if ($Compare) {
            $b = $before[$r.Key]
            $o["之前 CPU P90"] = if ($b) { Format-Ms $b.CpuP90 } else { "—" }
            $o["之前超时帧"] = if ($b -and $b.LateTotal -gt 0) { "{0:0.0}%" -f (100.0 * $b.Late / $b.LateTotal) } else { "—" }
        }
        [pscustomobject]$o
    }
    $table | Format-Table -Property * -AutoSize | Out-String -Width 400 | Write-Host
    Write-Host "单位 ms。CPU = 每帧 UI 线程 + RenderThread 的耗时；超时 = 超出这一帧截止时间多少，负数表示提前完成，> 0 的帧用户能看到掉帧。"
    Write-Host "帧数是每次迭代的中位数；超时帧是所有迭代合计。冷启动 TTID 是中位数。"
}
