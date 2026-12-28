# 性能：帧测量与基线配置

用于获取可对比的帧率数据、记录应用内掉帧以及在新增或大改页面后重新生成基线配置。

> 所有设备操作一律使用 `tools/perf/` 下带 `-Serial <序列号>` 的脚本或 `adb -s <序列号>`；`build.gradle.kts` 已自动拦截 `connected*`、`install*`、`uninstall*`、`generate*BaselineProfile`、`collect*BaselineProfile` 等会同时操作全部连接设备的 Gradle 任务。

## 重新生成基线配置

新增页面或大改核心列表/组件后，先将新页面加入 `baselineprofile/src/main/java/dev/toolbox/baselineprofile/UserPaths.kt`（按界面文字或 `contentDescription` 定位，不为此修改业务界面），再在模拟器或测试机（API 33+）上生成：

```powershell
.\gradlew.bat :app:assembleNonMinifiedRelease :baselineprofile:assembleNonMinifiedRelease
.\tools\perf\generate-baseline-profile.ps1 -Serial emulator-5554
```

- 规则只记录启动与路径用到的类/方法，与设备性能无关，模拟器产出可直接提交（`app/src/main/generated/baselineProfiles/{baseline,startup}-prof.txt`）。
- 若生成跑完但合并中断，可加 `-MergeOnly` 只拉取设备结果合并。`-GrantPermissions` 会授予麦克风、相机、位置、蓝牙等权限，**不要对个人主力机使用**；在模拟器上建议加上，否则这些页面只走到权限提示，生成不出它们真正用到的规则。
- `adb install` 安装 `profile` 包后，需手动触发预编译以验证基线生效：

```powershell
adb -s <序列号> install -r app\build\outputs\apk\profile\app-profile.apk
adb -s <序列号> shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE dev.toolbox/androidx.profileinstaller.ProfileInstallReceiver
adb -s <序列号> shell cmd package compile -m speed-profile -f dev.toolbox
adb -s <序列号> shell dumpsys package dev.toolbox | Select-String "status="   # 应含 speed-profile
```

## 测帧基准与掉帧排查

```powershell
.\gradlew.bat :app:assembleBenchmarkRelease :baselineprofile:assembleBenchmarkRelease
.\tools\perf\run-benchmark.ps1 -Serial <序列号>                         # 全路径，默认 5 次迭代
.\tools\perf\run-benchmark.ps1 -Serial <序列号> -Filter openTools       # 跑单条路径
.\tools\perf\run-benchmark.ps1 -Serial <序列号> -Compare build\perf-results\<基线>.json
```

- **模拟器数字不可当真**：模拟器 GPU/CPU 受宿主机调度影响，仅用于验证流程跑通；流畅度结论必须以真机同电量、同温度、同编译模式的 `-Compare` 结果为准。
- **关键指标**：对比前后改动主要看**超时帧数/比例（overrun > 0 ms）**与 **超时 P90 / P99**；单条路径 P99 突然放大通常表示某一帧在主线程做了重活，可从设备 `/sdcard/Android/media/dev.toolbox.baselineprofile/` 拉取 `*.perfetto-trace` 用 Perfetto 排查。
- **手动场景**：装 `profile` 包后用 `.\tools\perf\frames.ps1 -Serial <序列号> -Action reset` → 手动操作 → `-Action dump` 看 `gfxinfo`。
- **应用内掉帧日志**：`profile` 包离开页面或退后台会打印 `adb -s <序列号> logcat -s ToolboxJank`（含 `jankInTransition` 与 `cameraRelease` 统计）；`debug` / `release` 包中 `BuildConfig.JANK_STATS = false` 不采集。
