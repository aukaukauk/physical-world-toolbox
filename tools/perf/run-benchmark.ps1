<#
.SYNOPSIS
在一台设备上跑测帧基准（FrameBenchmarks），打印每条路径的帧耗时表，结果另存一份带时间戳的 JSON。

.DESCRIPTION
先构建两个 APK（经 R8、带基线配置的应用包和测试包）：
  .\gradlew.bat :app:assembleBenchmarkRelease :baselineprofile:assembleBenchmarkRelease
然后：
  .\tools\perf\run-benchmark.ps1 -Serial <序列号>
  .\tools\perf\run-benchmark.ps1 -Serial <序列号> -Filter openTools          # 只跑一条路径（FrameBenchmarks 里的方法名）
  .\tools\perf\run-benchmark.ps1 -Serial <序列号> -Filter dev.toolbox.baselineprofile.FrameBenchmarks
  .\tools\perf\run-benchmark.ps1 -Serial <序列号> -Compare build\perf-results\<旧的>.json   # 和以前的一次并排比较

注意：
- 会用 benchmarkRelease 包覆盖设备上已装的 dev.toolbox（同一个 debug 签名，数据保留）。跑完想换回日常用的包，重新装 profile 或 debug 包。
- 「不预编译」模式会清掉这个应用已有的编译结果（cmd package compile --reset），跑完系统会在空闲时重新编译。
- 默认不授予任何权限；-GrantPermissions 时才在每次迭代前授予工具页要的权限（见 UserPaths.kt）。
- 模拟器上的数字只说明流程通了，不能当真（见 docs/performance.md）。

.PARAMETER Serial
设备序列号（adb devices 里的那一列）。必填，没有默认值。
.PARAMETER Filter
只跑某个类或方法：不带点的当作 FrameBenchmarks 里的方法名（两种编译模式都跑），带点的原样传给 -e class（类名，或 类名#方法名[BaselineProfile] 这样带编译模式的全名）。
.PARAMETER GrantPermissions
授予麦克风权限后再走路径（声级计页有读数）。默认不授予。
.PARAMETER Iterations
每条路径、每种编译模式跑几次，默认 5。
.PARAMETER AppApk
应用 APK，默认 app/build/outputs/apk/benchmarkRelease/app-benchmarkRelease.apk。
.PARAMETER TestApk
测试 APK，默认 baselineprofile/build/outputs/apk/benchmarkRelease/baselineprofile-benchmarkRelease.apk。
.PARAMETER OutDir
结果 JSON 存到哪里，默认 build/perf-results（被 git 忽略）。
.PARAMETER Compare
以前存下的一份结果 JSON；给了就在表里多一列「之前的 P90」。
#>
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [string]$Filter,
    [switch]$GrantPermissions,
    [int]$Iterations = 5,
    [string]$AppApk,
    [string]$TestApk,
    [string]$OutDir,
    [string]$Compare
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\PerfCommon.ps1"
. "$PSScriptRoot\BenchmarkReport.ps1"
$script:Adb = Find-Adb
Assert-DeviceConnected $Serial

$app = Resolve-Apk $AppApk "app\build\outputs\apk\benchmarkRelease\app-benchmarkRelease.apk" ":app:assembleBenchmarkRelease"
$test = Resolve-Apk $TestApk "baselineprofile\build\outputs\apk\benchmarkRelease\baselineprofile-benchmarkRelease.apk" ":baselineprofile:assembleBenchmarkRelease"
Install-Apk $Serial $app
Install-Apk $Serial $test

Invoke-Adb $Serial shell rm -rf $DeviceOutputDir | Out-Null

$class = "$TestPackage.FrameBenchmarks"
if ($Filter) {
    if ($Filter.Contains(".")) {
        $class = $Filter
    } else {
        # FrameBenchmarks 是参数化的，方法的全名带编译模式（openTools[BaselineProfile]），只写方法名匹配不上
        # 方括号在设备的 shell 里是通配符，用单引号包起来原样传给 am instrument
        $class = "'" + ((@("BaselineProfile", "None") | ForEach-Object { "$TestPackage.FrameBenchmarks#$($Filter)[$_]" }) -join ",") + "'"
    }
}
$instrumentArgs = @(
    "-e", "class", $class,
    "-e", "androidx.benchmark.enabledRules", "Macrobenchmark",
    "-e", "toolbox.iterations", "$Iterations"
)
$emulator = Test-Emulator $Serial
if ($emulator) {
    Write-Host "这是模拟器：压掉 Macrobenchmark 的 EMULATOR 错误。数字只说明流程通了。" -ForegroundColor Yellow
    $instrumentArgs += @("-e", "androidx.benchmark.suppressErrors", "EMULATOR")
}
if ($GrantPermissions) { $instrumentArgs += @("-e", "grantPermissions", "true") }

if (-not $OutDir) { $OutDir = Join-Path $RepoRoot "build\perf-results" }
New-Item -ItemType Directory -Force $OutDir | Out-Null
$model = "$(Invoke-Adb $Serial shell getprop ro.product.model)".Trim() -replace '[^\w\-]', '_'
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$saved = Join-Path $OutDir "frames-$model-$stamp.json"

$lines = Invoke-Instrumentation $Serial $instrumentArgs
# 仪器化的完整输出（失败时的堆栈在这里）
$log = [IO.Path]::ChangeExtension($saved, ".instrument.txt")
[IO.File]::WriteAllLines($log, [string[]]$lines, (New-Object System.Text.UTF8Encoding($false)))
$jsonName = Get-DeviceFiles $Serial "*benchmarkData.json" | Select-Object -First 1
if (-not $jsonName) {
    Assert-InstrumentationPassed $lines
    throw "设备上 $DeviceOutputDir 里没有 *benchmarkData.json。"
}
Invoke-Adb $Serial pull "$DeviceOutputDir/$jsonName" $saved | Out-Null
Write-Host ""
Write-Host "结果：$saved（仪器化的完整输出在 $log）"
Write-Host ""
Show-BenchmarkReport -Path $saved -Compare $Compare
if ($emulator) { Write-Host "（模拟器上的数字，不能当真）" -ForegroundColor Yellow }

# 有失败的测试也照样把已有的结果打出来，最后再报错
Assert-InstrumentationPassed $lines
