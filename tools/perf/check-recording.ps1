<#
.SYNOPSIS
看一份导出的录制（CSV）断没断：一共多少行、哪里断开过、每一列最长空了多久。

.DESCRIPTION
在 app 里「记录」→ 点开那一条 →「保存到…」，把 CSV 拿到电脑上，然后：
  .\tools\perf\check-recording.ps1 -Csv <文件> -Every 1      # 「多久记一次」选的是 1 秒
  .\tools\perf\check-recording.ps1 -Csv <文件> -Every 0      # 选的是「全部」

第一列是从开始录算起的秒数，用的时钟在手机睡着时也走，所以录制中途睡过去会变成一个大间隔。
- 断开：相邻两行隔得超过间隔的 1.5 倍；「全部」是超过 1 秒。
- 最长空：某一列连着多久没有数。变了才报的数据源（光线、蜂窝）本来就会空很久，不算断。
- 第一行等选的数据源都有读数了才记，最多等 3 秒；停的时候不满一段的也记一行，不算在「应有」里。

.PARAMETER Csv
导出的文件。
.PARAMETER Every
多久记一次，秒。「全部」写 0。
#>
param(
    [Parameter(Mandatory = $true)][string]$Csv,
    [Parameter(Mandatory = $true)][double]$Every
)
$ErrorActionPreference = "Stop"
$invariant = [Globalization.CultureInfo]::InvariantCulture
$limit = if ($Every -gt 0) { $Every * 1.5 } else { 1.0 }

$reader = New-Object IO.StreamReader((Resolve-Path $Csv).Path, [Text.Encoding]::UTF8)
try {
    # 表头里的名字可能带引号、引号里有逗号；数据行只有数字
    $header = [regex]::Matches($reader.ReadLine().TrimStart([char]0xFEFF), '"(?:[^"]|"")*"|[^,]+') | ForEach-Object { $_.Value.Trim('"') }
    $columns = @($header | Select-Object -Skip 1)
    $filled = New-Object 'long[]' $columns.Count
    $last = New-Object 'double[]' $columns.Count
    $gap = New-Object 'double[]' $columns.Count
    $gapAt = New-Object 'double[]' $columns.Count
    $rows = 0; $first = 0.0; $previous = 0.0; $before = 0.0
    $breaks = New-Object System.Collections.Generic.List[object]
    while ($null -ne ($line = $reader.ReadLine())) {
        if (-not $line) { continue }
        $cells = $line.Split(',')
        $t = [double]::Parse($cells[0], $invariant)
        if ($rows -eq 0) { $first = $t; for ($c = 0; $c -lt $columns.Count; $c++) { $last[$c] = $t } }
        elseif ($t - $previous -gt $limit) { $breaks.Add(@($previous, ($t - $previous))) }
        $before = $previous; $previous = $t; $rows++
        for ($c = 0; $c -lt $columns.Count; $c++) {
            if ($cells[$c + 1]) {
                $empty = $t - $last[$c]
                if ($empty -gt $gap[$c]) { $gap[$c] = $empty; $gapAt[$c] = $last[$c] }
                $last[$c] = $t; $filled[$c]++
            }
        }
    }
} finally { $reader.Dispose() }
if ($rows -eq 0) { throw "一行数据都没有。" }

Write-Host ("{0} 行，第一行 {1:0.0} 秒，最后一行 {2:0.0} 秒" -f $rows, $first, $previous)
if ($Every -gt 0) {
    $rest = if ($rows -gt 1 -and $previous - $before -lt $Every * 0.9) { 1 } else { 0 }
    Write-Host ("应有 {0} 行，实有 {1} 行（都不算最后不满一段的）" -f ([int][Math]::Floor(($previous - $first) / $Every + 0.1) + 1), ($rows - $rest))
} else {
    Write-Host ("平均每秒 {0:0.0} 行" -f (($rows - 1) / [Math]::Max($previous - $first, 0.001)))
}
$total = 0.0; foreach ($b in $breaks) { $total += $b[1] }
Write-Host ("断开 {0} 处，共 {1:0.0} 秒" -f $breaks.Count, $total)
$breaks | Select-Object -First 50 | ForEach-Object { Write-Host ("  {0:0} 秒处，断 {1:0.0} 秒" -f $_[0], $_[1]) }
for ($c = 0; $c -lt $columns.Count; $c++) {
    # 最后一格有数以后一直空到结尾，也算空
    $tail = $previous - $last[$c]
    if ($tail -gt $gap[$c]) { $gap[$c] = $tail; $gapAt[$c] = $last[$c] }
    Write-Host ("{0}：{1} 格有数，最长空 {2:0.0} 秒（{3:0} 秒处起）" -f $columns[$c], $filled[$c], $gap[$c], $gapAt[$c])
}
