# tools/perf 下几个脚本共用的函数。不单独运行，由别的脚本 dot-source（. "$PSScriptRoot\PerfCommon.ps1"）。

$script:AppPackage = "dev.toolbox"
$script:TestPackage = "dev.toolbox.baselineprofile"
$script:Runner = "$TestPackage/androidx.test.runner.AndroidJUnitRunner"
# Macrobenchmark / BaselineProfileRule 的默认输出目录（additionalTestOutputDir 的默认值：测试 APK 的外部媒体目录）
$script:DeviceOutputDir = "/sdcard/Android/media/$TestPackage"
$script:RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path

# adb：先找 ANDROID_HOME，再找 ANDROID_SDK_ROOT，最后是 Android Studio 的默认位置（%LOCALAPPDATA%\Android\Sdk）
function Find-Adb {
    $roots = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)
    if ($env:LOCALAPPDATA) { $roots += (Join-Path $env:LOCALAPPDATA "Android\Sdk") }
    foreach ($root in $roots) {
        if (-not $root) { continue }
        $candidate = Join-Path $root "platform-tools\adb.exe"
        if (Test-Path $candidate) { return $candidate }
    }
    throw "找不到 adb.exe：请设置 ANDROID_HOME 指向 Android SDK。"
}

# 对指定设备跑 adb。每一条都带 -s，从不对「所有设备」动手
# 用法：Invoke-Adb <序列号> <adb 参数…>。故意不写 param()：这样「-r」「-w」这类参数原样传给 adb，不会被当成本函数的参数
function Invoke-Adb {
    $serial = $args[0]
    $rest = @($args | Select-Object -Skip 1)
    if (-not $serial) { throw "Invoke-Adb 缺少设备序列号" }
    # adb 把进度（pull 的「1 file pulled」等）写到 stderr；Windows PowerShell 在 Stop 模式下会把它当成错误，这里只看退出码
    $ErrorActionPreference = "Continue"
    & $script:Adb -s $serial @rest 2>&1 | ForEach-Object { "$_" }
}

function Assert-DeviceConnected {
    param([string]$Serial)
    $state = Invoke-Adb $Serial get-state
    if ($LASTEXITCODE -ne 0 -or "$state".Trim() -ne "device") {
        throw "设备 $Serial 没有连上（adb -s $Serial get-state 不是 device）。"
    }
}

function Test-Emulator {
    param([string]$Serial)
    $qemu = "$(Invoke-Adb $Serial shell getprop ro.kernel.qemu)".Trim() + "$(Invoke-Adb $Serial shell getprop ro.boot.qemu)".Trim()
    return $qemu -match "1"
}

# 在构建输出目录里找 APK；给了路径就用给的
function Resolve-Apk {
    param([string]$Given, [string]$Default, [string]$BuildHint)
    $path = if ($Given) { $Given } else { Join-Path $script:RepoRoot $Default }
    if (-not (Test-Path $path)) { throw "找不到 APK：$path。先构建：.\gradlew.bat $BuildHint" }
    return (Resolve-Path $path).Path
}

function Install-Apk {
    param([string]$Serial, [string]$Apk)
    Write-Host "安装 $Apk"
    $out = Invoke-Adb $Serial install -r -t $Apk 2>&1
    if ($LASTEXITCODE -ne 0 -or "$out" -notmatch "Success") { throw "安装失败：$out" }
}

# 跑仪器化测试，返回输出的全部行。am instrument -w 的退出码不反映测试结果，按输出判断
function Invoke-Instrumentation {
    param([string]$Serial, [string[]]$InstrumentArgs)
    $cmd = @("shell", "am", "instrument", "-w", "-r") + $InstrumentArgs + @($script:Runner)
    Write-Host ("adb -s $Serial " + ($cmd -join " "))
    $lines = New-Object System.Collections.Generic.List[string]
    Invoke-Adb $Serial @cmd 2>&1 | ForEach-Object {
        $line = "$_"
        $lines.Add($line)
        if ($line -match "INSTRUMENTATION_STATUS: (test|stream)=|INSTRUMENTATION_STATUS_CODE: -|FAILURES|OK \(|Tests run|INSTRUMENTATION_FAILED|shortMsg|Error") { Write-Host $line }
    }
    return $lines
}

function Assert-InstrumentationPassed {
    param([System.Collections.Generic.List[string]]$Lines)
    $text = $Lines -join "`n"
    if ($text -match "INSTRUMENTATION_FAILED|FAILURES!!!|INSTRUMENTATION_CODE: 0|Process crashed|OK \(0 tests\)" -or $text -notmatch "OK \(") {
        throw "仪器化测试没有全部通过：失败的测试和堆栈见仪器化的完整输出（或 adb -s <序列号> logcat 里的 TestRunner）。"
    }
}

# 设备上用 adb 拉文件时的路径：只取文件名，不经 shell 展开
# Macrobenchmark 每个文件写两份：不带时间戳的和带时间戳的（…-2026-12-04-17-53-18.txt），内容一样，只取不带时间戳的
function Get-DeviceFiles {
    param([string]$Serial, [string]$Pattern)
    $listing = Invoke-Adb $Serial shell ls $script:DeviceOutputDir
    $files = @($listing | ForEach-Object { "$_".Trim() } | Where-Object { $_ -like $Pattern })
    $plain = @($files | Where-Object { $_ -notmatch '-\d{4}-\d{2}-\d{2}-\d{2}-\d{2}-\d{2}\.' })
    if ($plain.Count -gt 0) { return $plain } else { return $files }
}
