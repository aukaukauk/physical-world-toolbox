<#
.SYNOPSIS
重新生成应用自己的基线配置（baseline profile）和启动配置（startup profile），写回 app/src/main/generated/baselineProfiles/。

.DESCRIPTION
先构建两个 APK（不经 R8 的应用包和测试包）：
  .\gradlew.bat :app:assembleNonMinifiedRelease :baselineprofile:assembleNonMinifiedRelease
然后：
  .\tools\perf\generate-baseline-profile.ps1 -Serial emulator-5554
脚本装上两个 APK，在这台设备上跑 BaselineProfileGenerator，把产出的规则拉回来，合并（去重、排序）后写进仓库。
之后重新打 release / profile 包，基线配置就进了 APK 的 assets/dexopt/baseline.prof。

不用 Gradle 的 generateBaselineProfile：那个任务会对所有连着的设备动手。
推荐在模拟器或测试机上生成（API 33 起不需要 root）。会覆盖设备上已装的 dev.toolbox（数据保留）。

.PARAMETER Serial
设备序列号（adb devices 里的那一列）。必填，没有默认值。
.PARAMETER GrantPermissions
在路径开始前授予工具页要的权限（麦克风、相机、位置、蓝牙等，见 UserPaths.kt），页面走到有读数、有画面的状态。默认不授予（页面显示权限提示，路径照样走完）。只在模拟器和测试机上用。
.PARAMETER AppApk
应用 APK，默认 app/build/outputs/apk/nonMinifiedRelease/app-nonMinifiedRelease.apk。
.PARAMETER TestApk
测试 APK，默认 baselineprofile/build/outputs/apk/nonMinifiedRelease/baselineprofile-nonMinifiedRelease.apk。
.PARAMETER MergeOnly
不装包、不重跑，只把设备上上一次跑出来的规则拉回来合并（跑完了、合并这一步没成功时用，省掉十几分钟）。
#>
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [switch]$GrantPermissions,
    [string]$AppApk,
    [string]$TestApk,
    [switch]$MergeOnly
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\PerfCommon.ps1"
$script:Adb = Find-Adb
Assert-DeviceConnected $Serial

if (-not $MergeOnly) {
    $app = Resolve-Apk $AppApk "app\build\outputs\apk\nonMinifiedRelease\app-nonMinifiedRelease.apk" ":app:assembleNonMinifiedRelease"
    $test = Resolve-Apk $TestApk "baselineprofile\build\outputs\apk\nonMinifiedRelease\baselineprofile-nonMinifiedRelease.apk" ":baselineprofile:assembleNonMinifiedRelease"
    Install-Apk $Serial $app
    Install-Apk $Serial $test

    # 清掉上次留下的输出，免得拉回旧文件
    Invoke-Adb $Serial shell rm -rf $DeviceOutputDir | Out-Null

    $instrumentArgs = @(
        "-e", "class", "$TestPackage.BaselineProfileGenerator",
        "-e", "androidx.benchmark.enabledRules", "BaselineProfile"
    )
    if (Test-Emulator $Serial) {
        # Macrobenchmark 在模拟器上默认报错（数字不可信）；生成规则不看数字，压掉这一条
        $instrumentArgs += @("-e", "androidx.benchmark.suppressErrors", "EMULATOR")
    }
    if ($GrantPermissions) { $instrumentArgs += @("-e", "grantPermissions", "true") }

    $lines = Invoke-Instrumentation $Serial $instrumentArgs
    Assert-InstrumentationPassed $lines
}

$work = Join-Path ([IO.Path]::GetTempPath()) ("toolbox-bp-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force $work | Out-Null
try {
    # @()：只有一个文件时函数返回的是字符串，两个字符串相加会拼成一个不存在的文件名
    $baselineFiles = @(Get-DeviceFiles $Serial "*-baseline-prof*.txt")
    $startupFiles = @(Get-DeviceFiles $Serial "*-startup-prof*.txt")
    if ($baselineFiles.Count -eq 0) { throw "设备上 $DeviceOutputDir 里没有 *-baseline-prof*.txt。" }
    foreach ($f in $baselineFiles + $startupFiles) {
        Invoke-Adb $Serial pull "$DeviceOutputDir/$f" (Join-Path $work $f) | Out-Null
    }

    $target = Join-Path $RepoRoot "app\src\main\generated\baselineProfiles"
    New-Item -ItemType Directory -Force $target | Out-Null
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    # 合并几份规则：去重，保留第一次出现的顺序（启动配置的顺序就是启动时用到的先后，R8 按它排 dex）
    function Merge-Rules([string[]]$files, [string]$out) {
        $seen = New-Object System.Collections.Generic.HashSet[string]([StringComparer]::Ordinal)
        $rules = New-Object System.Collections.Generic.List[string]
        foreach ($f in $files) {
            foreach ($line in [IO.File]::ReadAllLines((Join-Path $work $f))) {
                $rule = $line.Trim()
                if ($rule -and $seen.Add($rule)) { $rules.Add($rule) }
            }
        }
        [IO.File]::WriteAllText($out, (($rules -join "`n") + "`n"), $utf8)
        return $rules.Count
    }
    # 启动配置的规则也是基线配置的规则（startup 测试只产出启动配置），两份都并进 baseline-prof.txt
    $n = Merge-Rules ($baselineFiles + $startupFiles) (Join-Path $target "baseline-prof.txt")
    Write-Host "baseline-prof.txt：$n 条规则（来自 $(($baselineFiles + $startupFiles) -join '、')）"
    if ($startupFiles.Count -gt 0) {
        $m = Merge-Rules $startupFiles (Join-Path $target "startup-prof.txt")
        Write-Host "startup-prof.txt：$m 条规则（来自 $($startupFiles -join '、')）"
    }
    $own = @(Select-String -Path (Join-Path $target "baseline-prof.txt") -Pattern "Ldev/toolbox/" -SimpleMatch).Count
    Write-Host "其中 Ldev/toolbox/ 开头的规则：$own 条"
    Write-Host "写到 $target。重新打 release / profile 包后生效。"
} finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
