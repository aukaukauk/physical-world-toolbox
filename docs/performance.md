# 性能：帧测量和基线配置

写给以后维护的人。动效、页面改了以后，用这里的办法拿到前后可比的帧数字；加了新页面以后重新生成基线配置。

## 有哪些东西

| 东西 | 在哪里 | 做什么 |
| --- | --- | --- |
| 用户路径 | `baselineprofile/src/main/java/dev/toolbox/baselineprofile/UserPaths.kt` | 生成基线配置和测帧共用的一套操作：冷启动、首页滚动、切页签、分类页、三个工具（水平仪、声级计、振动频谱）、搜索、数据源详情、记录详情 |
| 基线配置生成器 | `BaselineProfileGenerator.kt`（同一目录） | 走一遍启动和用户路径，产出基线配置（baseline profile）和启动配置（startup profile） |
| 测帧基准 | `FrameBenchmarks.kt`（同一目录） | 每条路径一个 `FrameTimingMetric` 基准，冷启动另加 `StartupTimingMetric`；两种编译模式各跑一遍 |
| 我们自己的规则 | `app/src/main/generated/baselineProfiles/baseline-prof.txt`、`startup-prof.txt` | 生成器的产出，提交进仓库，所有非 debug 包都打进去 |
| 脚本 | `tools/perf/` | `generate-baseline-profile.ps1`、`run-benchmark.ps1`、`frames.ps1`（都要 `-Serial`，没有默认值） |
| 应用内掉帧记录 | `app/src/main/java/dev/toolbox/core/perf/JankTracking.kt` | 只在 profile 包里：按页面统计卡顿帧，离开页面或退到后台时往 logcat 打一行（标签 `ToolboxJank`） |

`:baselineprofile` 是 `com.android.test` 模块，目标是 `:app`。`androidx.baselineprofile` 插件在应用里建出两个构建类型：

- `nonMinifiedRelease`：不经 R8、不可调试、profileable。**生成基线配置用它**：规则里是源码里的类名和方法名，
  打 release / profile 包时 AGP 按 R8 的映射改写成混淆后的名字（官方的做法，不要对着混淆过的包生成）。
- `benchmarkRelease`：和 release 一样经过 R8、带基线配置，profileable。**测帧用它**，数字和用户装的 release 包最接近。

两个都用 debug 签名，可以直接 `adb install -r` 盖在 debug / profile 包上（数据保留）。

## 绝对不要跑的 Gradle 任务

`connected*`、`install*`、`uninstall*`、`generateBaselineProfile`、`collect*BaselineProfile`：它们会对**所有连着的设备**动手
（插件的设备任务默认用连着的设备）。电脑上连着自己的手机时尤其不要跑。Gradle 只用来构建 APK，装包和运行一律用
`tools/perf/` 里的脚本，脚本里每条 adb 命令都带 `-s <序列号>`。

## 重新生成基线配置

**什么时候要做**：加了新页面、新工具，或者大改了某一页（换了组件、换了列表的写法）以后。没覆盖到的页面第一次打开时还是解释执行，
动画的头几帧容易掉。新页面要先在 `UserPaths.kt` 里加进路径（按文字和 contentDescription 找元素，不要为了测试去改界面代码），再生成。

```powershell
.\gradlew.bat :app:assembleNonMinifiedRelease :baselineprofile:assembleNonMinifiedRelease
.\tools\perf\generate-baseline-profile.ps1 -Serial emulator-5554
```

- 用模拟器或测试机（API 33 起不需要 root）。规则只记「哪些方法、哪些类用到了」，和设备快慢无关，模拟器生成的规则可以直接用。
- 脚本装上两个包，跑 `BaselineProfileGenerator` 的两个测试：`startup`（冷启动到首页，进启动配置）和 `journeys`（其余路径），
  把设备上 `/sdcard/Android/media/dev.toolbox.baselineprofile/` 里的 `*-baseline-prof.txt`、`*-startup-prof.txt` 拉回来，
  去重合并后写进 `app/src/main/generated/baselineProfiles/`，最后打印规则条数和其中 `Ldev/toolbox/` 开头的条数。
- 默认不授予权限，声级计页停在权限提示上；想让它走到有读数的状态加 `-GrantPermissions`（会在设备上授予麦克风权限，**不要对用户的手机用**）。
- 跑完了、合并那一步没成功（脚本报错、连接断了）时，加 `-MergeOnly` 只把设备上已有的结果拉回来合并，不用重跑十几分钟。
- 生成完看一眼 `git diff --stat`，提交两个 txt。

**检查生效了没有**：

1. `.\gradlew.bat assembleProfile`，APK 里的 `assets/dexopt/baseline.prof` 应该比只有库自带规则时大得多
   （只有库规则时约 10 KB，加上我们的规则后见下面「现在的数字」）。
2. 装到设备上（`adb install` 装的包，系统不会自己读 APK 里的基线配置，要让 profileinstaller 写一次），再编译、看状态：

   ```powershell
   adb -s <序列号> install -r app\build\outputs\apk\profile\app-profile.apk
   adb -s <序列号> shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE dev.toolbox/androidx.profileinstaller.ProfileInstallReceiver
   adb -s <序列号> shell cmd package compile -m speed-profile -f dev.toolbox
   adb -s <序列号> shell dumpsys package dev.toolbox
   ```

   「Dexopt state」里应该是 `[status=speed-profile]`。不发那条广播直接编译，得到的是 `[status=verify]`（没有配置可用）；
   正常打开应用几秒后 profileinstaller 也会自己写。从应用商店装的包不需要这一步。
3. 启动配置（startup profile）由 R8 用来排 dex：启动要用的类放进第一个 dex 文件。只有经过 R8 的包（release、profile、benchmarkRelease）里才生效。

## 测帧

```powershell
.\gradlew.bat :app:assembleBenchmarkRelease :baselineprofile:assembleBenchmarkRelease
.\tools\perf\run-benchmark.ps1 -Serial <序列号>                       # 全部路径，默认 5 次迭代，约半小时
.\tools\perf\run-benchmark.ps1 -Serial <序列号> -Filter openTools     # 只跑一条（两种编译模式都跑）
.\tools\perf\run-benchmark.ps1 -Serial <序列号> -Compare build\perf-results\<上次的>.json
```

- 每条路径跑两种编译模式：`BaselineProfile`（只按包里的基线配置预编译，相当于用户刚装上、系统还没按使用情况编译时）
  和 `None`（完全不预编译，最差情况）。两行的差就是基线配置的效果。
- 每次迭代前杀进程、冷启动到首页（不计时），计时的只有路径本身，所以测的是「这一页这次第一次打开」。默认 5 次，`-Iterations` 改。
- 结果 JSON 存进 `build/perf-results/frames-<机型>-<时间>.json`（不进仓库），旁边的 `.instrument.txt` 是仪器化的完整输出（测试失败时的堆栈在里面），表格打在屏幕上。
- 会用 benchmarkRelease 包覆盖设备上的 dev.toolbox；跑完想用回平时的包，重新装 profile 或 debug 包。
  `None` 模式会清掉这个应用已有的编译结果，系统之后会在空闲时重新编译。
- 默认不授予任何权限；`-GrantPermissions` 才授予麦克风权限。在别人的手机上跑之前先问。

### 怎么读数字

| 列 | 意思 |
| --- | --- |
| 帧数 | 这条路径每次迭代画了多少帧（中位数）。改了动效以后帧数变了，说明动画的时长或者有没有在空转变了 |
| CPU P50 / P90 / P99 | 每帧 UI 线程 + RenderThread 的耗时（ms）。120 Hz 屏一帧的预算是 8.3 ms，60 Hz 是 16.7 ms |
| 超时 P50 / P90 / P99 | 每帧比截止时间晚了多少（ms，Android 12 起才有）。负数是提前完成；**> 0 的帧用户能看到掉帧** |
| 超时帧 | 所有迭代里超时 > 0 的帧数和比例。比较前后改动主要看它和超时 P90 / P99 |
| 冷启动 TTID | 只有 `startup`：从启动到第一帧的中位数 |

- 比较前后时，同一台手机、同样的电量和温度、同一种编译模式，各跑一次，用 `-Compare` 并排看。相差几个百分点是噪声。
- 一条路径的 P99 比别的高一个量级，通常是某一帧做了重活（第一次建相机、读大文件、在转场中订阅传感器），
  每次迭代的 Perfetto 跟踪留在设备上的 `/sdcard/Android/media/dev.toolbox.baselineprofile/`（`*.perfetto-trace`，下次运行前清掉），
  `adb -s <序列号> pull` 下来用 Android Studio 或 ui.perfetto.dev 打开，看是哪一帧、在做什么。
- 帧数据只说明「有没有掉帧」，不说明动画好不好看；弹簧参数、时长要另外看。

### 模拟器上的数字为什么不能当真

模拟器的 GPU 是宿主机模拟的，CPU 和宿主机上别的程序抢时间，刷新率、vsync 都和真机不一样。Macrobenchmark 默认在模拟器上直接报错，
脚本发现是模拟器时传 `androidx.benchmark.suppressErrors=EMULATOR` 压掉这个错误，只为了验证流程能走通。
**判断流畅不流畅只看真机的数字**。

## 手动看帧：`frames.ps1`

自动路径覆盖不到的操作（某个手势、某个读数在动时），手动做一遍再看系统的帧统计：

```powershell
.\tools\perf\frames.ps1 -Serial <序列号> -Action reset
# 在手机上做一遍要看的动作
.\tools\perf\frames.ps1 -Serial <序列号> -Action dump
```

`dump` 打印 reset 以来的总帧数、卡顿帧数和比例、帧耗时 P50 / P90 / P95 / P99，以及卡顿的原因计数（来自 `dumpsys gfxinfo dev.toolbox`）。
装 profile 包看（debug 包本身慢，数字没有意义）。只读、清空系统的帧统计，不改别的设置。

## 应用内掉帧记录：`ToolboxJank`

profile 包（`assembleProfile`）里，`JankTracking` 用 JankStats 统计每一帧：

- 导航图把当前页面的路由（例如 `category/{category}`、`tool/level`）、「是不是在转场中」和「相机是不是在释放中」交给 JankStats，
  每一帧都带着这几个状态。转场中 = 返回栈里同时可见的条目多于一个（打开、返回的动画期间）。相机释放中 = 离开相机工具后
  延后释放还没做完，或者 AR 会话正在暂停、关闭。
  点开一页的那一刻路由就换成新页面，所以打开和返回的转场帧都算在要去的那一页上。
- 离开一个页面或应用退到后台时打一行汇总：

```
adb -s <序列号> logcat -s ToolboxJank
I ToolboxJank: page=tool/level frames=412 jank=3 (0.7%) jankInTransition=2 cameraRelease=0/0 worst=21.4ms reason=离开
```

`frames` 总帧数，`jank` 卡顿帧数（JankStats 的判定：这一帧的耗时超过刷新间隔的 2 倍），`jankInTransition` 其中发生在转场中的，
`cameraRelease` 相机释放中的卡顿帧数 / 帧数，`worst` 最慢的一帧（CPU 耗时）。用户自己在手机上用一段时间，再看 logcat，就知道哪一页卡。

相机和 AR 的打开、释放各步骤另有日志（标签 `CameraSession`、`ArMeasure`，每步耗时、延后释放等了多久、为什么是这时），
在 systrace / Perfetto 里也各有一段（`CameraSession.*`、`CameraPreview.*`、`ArMeasure.*`）。

- debug 包、release 包里 `BuildConfig.JANK_STATS` 是 false，什么也不做（release 里 R8 把整段去掉）。
- 回调在 JankStats 的后台线程上，只做计数，不分配对象、不每帧打日志。

## 现在的数字

每次重新生成基线配置后更新这一节。

**基线配置**（2026-12，API 36 模拟器上生成）：

| | 只有库自带的规则 | 加上我们的规则 |
| --- | --- | --- |
| `baseline-prof.txt` 规则条数 | — | 32,715（其中 `Ldev/toolbox/` 6,129） |
| `startup-prof.txt` 规则条数 | — | 21,168 |
| profile 包里 `assets/dexopt/baseline.prof` | 10,525 字节，2,177 个类 | 13,266 字节（上一次生成时 12,920 字节，3,729 个类） |
| profile 包的 dex | 1 个 `classes.dex` | 启动用到的类单独放进 `classes.dex`，其余在 `classes2.dex` |
| 装上、写入配置后的 `dumpsys package` | `[status=speed-profile]` | `[status=speed-profile]`，参考配置约多 40%（上一次生成时量的：35,110 行比 24,906 行） |

R8 会把很多小方法内联进调用方，所以我们的几千条方法规则（上一次生成时 4,991 条）经过 R8 后剩约 1,500 条（内联掉的方法已经包含在调用方里），
二进制配置是压缩过的，大小只多了约四分之一，这是正常的。

**测帧**：目前只在模拟器上跑通过（数字不能当真，见上面）。第一次在真机上跑完后，把那份 JSON 存好，以后的改动都和它比。
