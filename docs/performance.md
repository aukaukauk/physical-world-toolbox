# 性能：帧测量与基线配置

用于获取可对比的帧率数据、记录应用内掉帧以及在新增或大改页面后重新生成基线配置。

> 所有设备操作一律使用 `tools/perf/` 下带 `-Serial <序列号>` 的脚本或 `adb -s <序列号>`；`build.gradle.kts` 已自动拦截 `connected*`、`install*`、`uninstall*`、`generate*BaselineProfile`、`collect*BaselineProfile` 等会同时操作全部连接设备的 Gradle 任务。

## 重新生成基线配置

新增页面或大改核心列表/组件后，在模拟器或测试机（API 33+）上重新生成。工具和数据源的每一页会自动走到，不用登记；要让某个操作（切分段、滚动、点开说明卡）也算进去，才改 `baselineprofile/src/main/java/dev/toolbox/baselineprofile/UserPaths.kt`（按界面文字或 `contentDescription` 定位，不为此修改业务界面）：

```powershell
.\gradlew.bat :app:assembleNonMinifiedRelease :baselineprofile:assembleNonMinifiedRelease
.\tools\perf\generate-baseline-profile.ps1 -Serial emulator-5554
```

- 规则只记录启动与路径用到的类/方法，与设备性能无关，模拟器产出可直接提交（`app/src/main/generated/baselineProfiles/{baseline,startup}-prof.txt`，这两份每次整个覆盖，不要手改）。
- 模拟器没有的硬件（NFC、红外、USB、厂商私有传感器、蓝牙周围设备）走不到真正用到的代码，这些页面按包名写在手写的 `app/src/main/baseline-prof.txt` 里。新增这类页面时加一行；包名后面写成 `包/*;->**(**)**`，少了分号一条都对不上，而且不会报错。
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

- **动画途中掉没掉帧**：`benchmarkRelease` 包把换页、面板收放标成 `Motion.page`、`Motion.panel`（`traceMotion`）。用 Perfetto 抓 `view`、`gfx` 和 `android.surfaceflinger.frametimeline`，只看这几段里相邻两帧上屏隔了多久；动画没开始、已经停下时帧本来就少，不算。
- **先看屏幕此刻是多少赫兹**：系统会自己降档。取景画面每秒 60 帧，整块屏就可能降到 60 Hz，动画帧帧准时也显得不顺，`RefreshBoost` 管的就是这个。有的系统把普通应用限在 90 Hz，那是系统的设定，不去绕。

## 逐页巡检

每一页「打开时」和「停稳后」各用多少 CPU、每秒画几帧，一条命令走完全部页面（约 15 分钟）：

```powershell
adb -s <序列号> install -r app\build\outputs\apk\benchmarkRelease\app-benchmarkRelease.apk
adb -s <序列号> shell cmd package compile -m speed -f dev.toolbox
.\tools\perf\walk-pages.ps1 -Serial <序列号>
.\tools\perf\walk-pages.ps1 -Serial <序列号> -Pages 加速度计,照度计 -Compare build\perf-results\pages-<上一次>.json
```

- 只在同一台手机、同样的编译方式下比。装完包先走一遍再计数：头几分钟系统还在编译代码，数字偏大。
- 手机平放在桌上，亮度固定；屏幕每秒刷新多少次、「减少动画」开没开，新旧两次要一样。工具会记住上次选的单位和档位，比之前先对齐。
- 脚本会自己点屏幕。系统更新提示、来电这些挡在前面时它会停下来，免得按到弹窗上的按钮；关掉弹窗再重跑。
- 模拟器画得慢，加 `-Pace 3`：页面还没展开完就点下一处，点了没反应，量到的是别的页。
- 停稳后没有东西在动的页面，帧/秒应该接近 0。不为 0 就是有地方在空转。
- 「离开 3 秒后还占着东西」是退回分类页 3 秒后还开着的传感器、麦克风、相机、放音和常亮，应该没有这一行。带输入框的页面第一次返回可能只收键盘，被点到名时手动再看一次。

## 占用、内存和录制

```powershell
.\tools\perf\holds.ps1 -Serial <序列号>                          # 这一刻占着哪些硬件和唤醒锁
.\tools\perf\memory.ps1 -Serial <序列号> -Minutes 60             # 停在一页上，一小时里每 5 分钟量一次内存
.\tools\perf\check-recording.ps1 -Csv <导出的 CSV> -Every 1      # 录制断没断、少没少行；「多久记一次」选「全部」时写 0
```

- 前两个只读，不改手机上任何东西。`holds.ps1` 加 `-Wait 5` 可以先去按 Home 或锁屏再看。
- 后台录制时只该有在录的数据源、一个前台服务和唤醒锁 `toolbox:recording`；停止后都要没有。
- 内存看 Java 堆和原生堆：量之前系统先让 app 回收一遍，还一直往上涨就是有东西没放。
- 显存另外看 `dumpsys gfxinfo dev.toolbox` 里的 `RenderTarget`：来回开关同几页，减去 purgeable 以后还在涨，就是有图没还。带模糊的画法（`BlurMaskFilter`）按路径这个对象缓存结果，每次新建路径就多留一张，所以浮动元素的阴影各页共用一份轮廓（`FloatingHalo.kt`）。

## 画面怎么写才不费电

Compose 里任何一处失效，整个窗口都要重画一遍；测量或摆放变了也一样。所以每帧都变的东西按下面的写法（公共控件里已经是这样）：

- **会动的图形**用 `LiveCanvas` / `Modifier.liveDraw` / `liveDrawWithCache`（`ui/components/LiveDraw.kt`），不用 `Canvas` / `drawBehind` / `drawWithCache`：图形录在自己的一块里，变了只重画它。里面不动的部分（刻度、网格、文字）用 `StillPicture` 录一次反复贴，凡是会改变样子的输入都要写进 key。
- **每帧变的值**只在绘制或 `graphicsLayer { }` 里读，不在组合里、也不在 `Modifier.layout` / `offset { }` 里读。组合里只关心「有没有读数、是哪一种状态」时用 `rememberStructure`。
- **会跳的数字**把取数的 lambda 传给 `NumericText` / `HeroReading` / `ReadingCard`，不传字符串。数字格式化用 `fixed`（`core/Decimals.kt`），不用 `String.format`；带参数的文案一直在变时用 `rememberPhrase`，在组合外面拼。读屏的整句用 `Modifier.spoken { }`，有人问才拼。换得多快由 `HeroReading` / `ReadingCard` / `ReadingTile` 按 `DigitPace` 管，页面只管给最新的；`NumericText` 和直接写的 `Text` 自己不管，外面套 `rememberPacedText`；能锁定的页面把 `held` 传给 `ToolScaffold`，单位会变的把 `unit` 传给同一个控件，不然按下锁定、换单位以后，数字要过一会儿才跟上。
- **来得快的目标**（电平、频谱柱）用 `glide` 每帧靠近一点，不要来一个目标就重开一次动画：动画的第一帧总停在起点，一秒来 50 个目标时大半时间都在原地。上下圆角不一样的柱子用 `BarBrush` 画，不拼路径。
- **圆角**：面板里的图形离边够远就不裁（`clipContent = false`）。每帧变的内容不要套 `clip(平滑圆角)`，那要在 CPU 上每帧画一张蒙版；纯色底用 `background(颜色, 形状)`，画面用 `SmoothCornerCovers` 盖角。里面的行会滑动、内容会换高矮的卡片加 `clipToBounds()` 按矩形裁，不然动到一半会露在卡片外面。
- **几样东西同一帧一起变**：一页里的数字、曲线、小仪表各刷各的，屏幕就要多画几倍的帧。`perFrame()` 会自己对齐，同一路读数的数字和曲线两边都用它，不要一边换成别的节拍。`onBeat()` 只给跟着 `glide` 逐拍走的图形用的数字（声级计、频谱仪：柱子每拍走一步，数字等在同一拍）。
- **停得下来**：弹簧、惯性这类自己往前走的动画，要有「和目标差得看不出来就停」的判断，否则传感器的一点噪声会让它一直空走。挪得很慢的小图形（数据源列表里的小仪表）隔一帧画一次，看不出差别。
- **看不出变化就不发**：给界面的读数用 `stateInScreenWhenChanged`；慢的刷新用定时节拍，不等屏幕的帧。录制、统计照旧吃每一条原始读数，不受影响。
- 相机、视频这类普通 View 放进页面时，外面包一层 `LiveViewHost`。

## 换页时主线程留给动画

- 从停着开始的动画先把第一帧原地画好，等帧又准时了再开动（`FrameMotion.waiting`，平时约两帧）：新页面的组合、排版、第一次上色都在这一帧里做完，底色还全盖着，看不见。途中有一帧还是晚了，动画整段顺延，不跳。
- 要画很久的静态图在后台线程画好再换上（光码传输的圆孔遮罩）。
- 盖在下面、转场里一直露着的首页，有页面在动时不刷新读数和小仪表（`rememberPagesStill`），停稳了再接着刷；读数一变就要排版、重画图形，会拖慢正在走的动画。
- 要等系统服务答复的收尾（关相机、关 NFC 读卡），等 `PageTransitionCount` 归零再做，不放在 `onDispose` 里当场做。屏幕常亮的开关也是：改窗口标志会让系统重新安排窗口（`KeepScreenOn` 已经处理）。
- 收起、放出系统栏也要让系统重新安排窗口，全屏的动画停稳以后才收（`ImmersiveMode` 已经处理），中途反向时就不用收了又放。
- `shouldShowRequestPermissionRationale` 要问系统，慢的时候十几毫秒：先看本地记的状态，用得着才问（`PermissionGate`）。
- 别的页还在动时打开的新页面，分几帧搭好、量好再露出来（`StagedPage`），这之前底色一直盖着。
- 首页、分类页被盖住时留着不拆，退回来不用重新搭。首页的三个页签也都留着，闲下来时一行一行先搭好（`KeptTab`、`PrepareTabs`）；藏着的页签不跟读数。
- 一屏有十几个的格子不要用 `SubcomposeLayout` 组合两份来量高度，问固有高度就够了（`TileGrid`）。

## 锁定以后硬件关不关

点「锁定」「暂停」以后画面停着，看重新打开要等多久：

- **要等的留着**：相机、定位、旋转向量（有的手机约四分之一秒），点「继续」马上就是现在的读数。陀螺仪也留着，关了角度接不上。
- **不用等的关掉**（0.1 秒以内，感觉不到）：重力、激光测距、麦克风。继续以后，头一条新读数来之前接着显示锁定时的，不闪成「—」。
- 取色仪「贴屏」停在结果上时，光线和距离传感器都关掉：再测一个本来就要先等屏幕亮起来。
