# 交接：开发环境从 Windows 换到 macOS

写于 2026-12-04。给在新电脑上接手的人和 Claude 的新会话看：仓库之外还要带什么、Mac 上怎么搭环境、哪些做法是 Windows 专用的、现在做到哪、还有什么没定。

代码怎么写不在这里重复，看 [`architecture.md`](architecture.md)、[`design-system.md`](design-system.md)、[`recording.md`](recording.md)、[`performance.md`](performance.md)。

## 现在的状态

- **代码**：全部在 GitHub 的 `main` 上，没有别的分支要带。交接前最后一个功能提交是 `cdcc5a2`（换配色）。
- **范围**：46 个工具、录制和导出、「记录」页签、搜索都已做完，见 [`README.md`](../README.md)。
- **检查**：2026-12-04 在 Windows 上完整构建通过，1880 个单元测试全过，lint 没有错误。
- **手机**：Pixel 8 上装的是 `cdcc5a2` 的 profile 包。红米这段时间没有连过电脑，装的是较早的版本，具体哪一版没有核对。
- **下一步**：用户准备在这一版上试用，然后提新的设计意见，并重新整理要保留的功能列表。在那之前没有排好的开发任务。

最近三轮改的都是观感，结论如下，不要改回去：

| 事项 | 定下来的做法 |
| --- | --- |
| 返回 | 只用系统返回手势，预测性返回保持关闭，不加应用内的侧滑返回或别的返回方式 |
| 动效 | 要跟手、要顺滑；规格都在 `ui/theme/Motion.kt`，页面里不要自己写时长 |
| 阴影 | 浮起的元素用四周均匀的一圈淡影，不是从上往下打光；数值在 `ui/components/FloatingHalo.kt` |
| 配色 | 固定的柔和配色（v3），不跟壁纸取色；文字用 `ink`，大面积深色块用 `inkFill`，见 `design-system.md` 的颜色表 |

## 仓库里没有、要手工带过去的

| 东西 | 在旧电脑的哪里 | 放到 Mac 的哪里 | 说明 |
| --- | --- | --- | --- |
| 设计参考 | 仓库根目录的 `.design-ref/` | 仓库根目录 | 产品需求文档和网页原型的源码。已被 `.gitignore` 忽略，**不能提交，也不能把里面的内容抄进仓库** |
| Codex 任务说明 | 仓库根目录的 `.codex-tasks/` | 仓库根目录 | 可选。已被 `.gitignore` 忽略 |
| 调试签名 | 用户目录下的 `.android/debug.keystore` | `~/.android/debug.keystore` | 见下面一段 |

**调试签名为什么要带**：平时装到设备上的构建类型（debug、profile、基准用的两个）都用本机的调试签名。Mac 上会生成一个新的，和手机上已装的应用签名不一样，`adb install -r` 会报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。两个办法选一个：

- 把旧电脑的 `debug.keystore` 拷到 Mac 的 `~/.android/`（先于第一次构建），手机上的应用可以直接覆盖安装。
- 不拷，先在手机上卸载应用再装。手机上录下的记录和已授予的权限会丢。

不用带的：

- `local.properties`：只有本机的 SDK 路径，Mac 上由 Android Studio 重新生成。
- `build/`、`.gradle/`、`.kotlin/`：构建产物和缓存。
- 旧电脑上 `.claude/worktrees/` 里的工作区和 `worktree-agent-*` 分支：都已合并进 `main`。
- Claude 在旧电脑上的记忆和会话记录：带不过去，要紧的约定都写在下面「工作约定」里。新会话读完后应当把其中长期有效的几条存进自己的记忆。

## 在 Mac 上搭环境

1. 装 Android Studio 2026.2 或更新版本，用它自带的 JBR（JDK 25）。
2. 用 SDK Manager 装：Android SDK Platform 37.2 和 36、Build-Tools、Platform-Tools、Emulator、Command-line Tools。
3. 克隆仓库，设置提交身份。邮箱用 GitHub 的 noreply 地址，和已有提交保持一致（`git log -1 --format=%ae` 能看到）。
4. 把上一节的三样东西放好。
5. 构建并跑检查：

```shell
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
./gradlew assembleDebug testDebugUnitTest lintDebug assembleProfile
```

应该看到构建成功、1880 个测试通过。编译警告按错误处理，有警告就过不了。

以上步骤还没有在 Mac 上实际走过，路径是 Android Studio 的默认位置。

### 模拟器

旧电脑上用的模拟器叫 `toolbox`：Pixel 10 的机型，API 36 的 Google APIs 镜像，1080 × 2424，密度 420，内存 2 GB。Apple 芯片的 Mac 要用 arm64 的镜像（旧电脑是 x86_64）：

```shell
sdkmanager "system-images;android-36;google_apis;arm64-v8a"
avdmanager create avd -n toolbox -d pixel_10 -k "system-images;android-36;google_apis;arm64-v8a"
emulator -avd toolbox -no-window -no-boot-anim    # 不需要窗口时这样启动，用 adb 截图看
```

`sdkmanager` 和 `avdmanager` 在 `$ANDROID_HOME/cmdline-tools/latest/bin`，`emulator` 在 `$ANDROID_HOME/emulator`。怎么往模拟器里喂传感器读数见 README「在模拟器上看读数」。

### 手机

新电脑第一次连手机时，手机会弹出「允许 USB 调试」，要在手机上点允许。序列号用 `adb devices` 看，不要写进仓库里的任何文件。

## Windows 专用、在 Mac 上要换掉的

- **构建锁和模拟器锁**。几个工作区同时开发时，同一时刻只跑一个 Gradle 构建、只让一个代理用模拟器。旧电脑上靠两个放在临时目录里的 PowerShell 脚本（用系统的命名互斥量），没有进仓库，Mac 上要重新做。macOS 自带的 `lockf` 应该够用，没有试过：

  ```shell
  lockf /tmp/toolbox-gradle.lock ./gradlew assembleDebug testDebugUnitTest lintDebug assembleProfile --console=plain
  lockf /tmp/toolbox-emulator.lock ./你的脚本.sh
  ```

- **`tools/perf/` 下的脚本**（测帧、生成基线配置、看帧统计）是 PowerShell 写的，找 adb 时写死了 `platform-tools\adb.exe`。在 Mac 上不能直接用：要么装 PowerShell 7 并改 `PerfCommon.ps1` 里找 adb 的几行，要么改写成 shell。**这件事还没做**，做之前测不了帧，也重新生成不了基线配置。
- **文档里的命令**（README 的构建一节、`performance.md`）是 PowerShell 写法，`.\gradlew.bat` 换成 `./gradlew`，反斜杠换成斜杠。
- **换行**。仓库里存的是 LF，Windows 的工作区检出成 CRLF，Mac 上是 LF，由 `.gitattributes` 管，不用另外设置。

## 装到手机上

给用户试用时装 profile 包（release 的优化加调试签名，带应用内掉帧记录），不要装 debug 包：debug 包慢，动画的观感不作数。

```shell
adb -s <序列号> install -r app/build/outputs/apk/profile/app-profile.apk
adb -s <序列号> shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE \
    dev.toolbox/androidx.profileinstaller.ProfileInstallReceiver      # 应返回 result=1
adb -s <序列号> shell cmd package compile -m speed-profile -f dev.toolbox
adb -s <序列号> shell dumpsys package dev.toolbox | grep status=      # 应是 speed-profile
```

模拟器上装 debug 包（`app/build/outputs/apk/debug/app-debug.apk`）。它多一个桌面入口「工具箱 · 组件」；用 adb 启动应用时要指明 `dev.toolbox/.MainActivity`，否则可能打开的是组件展示页。

## 工作约定

和用户之间定下来的做法，新会话照着做。

**仓库和提交**

- 仓库是公开的。产品需求文档和原型源码只放在 `.design-ref/`，不提交、不引用原文。用户的邮箱、手机序列号、本机路径也不进仓库。
- 只有用户说了才推送。平时只提交到本地。
- 提交说明用英文：一句祈使句的标题，加一段说明为什么这样改。

**构建**

- 提交前跑完整检查：`assembleDebug testDebugUnitTest lintDebug assembleProfile`。
- 同一时刻只跑一个构建；构建期间不改工作区里的文件；不要执行 `gradlew --stop`（别的工作区共用同一个守护进程）。
- 不跑会碰设备的 Gradle 任务（`installDebug`、`connectedAndroidTest` 等）：它们会对所有连着的设备执行，包括用户的手机。安装一律用 `adb -s <序列号> install`。`performance.md` 里还有一份「绝对不要跑的 Gradle 任务」。

**设备**

- 子代理只用模拟器，每条 adb 命令都带 `-s emulator-5554`，不碰真机。真机只由主会话操作。
- 不替用户解锁手机、不输入密码。在用户的手机上授予运行时权限或改安全设置之前先问。
- 模拟器看不了的页面（蓝牙、NFC、USB、红外、AR、UWB、RTT）不要说成「验证过」。

**分工**

- 大块的工作由主会话拆开，交给子代理在各自的 git 工作区里做，每个代理只改分给它的文件；主会话负责评审、合并、构建和装机。阴影、配色这类小的设计迭代由主会话直接做。
- 界面相关的工作一律由 Claude 做。协议、存储、算法这些不涉及界面的部分，需要时可以写成任务说明放进 `.codex-tasks/`，交给本机的 Codex 在单独的工作区里做。
- 给用户看设计上的取舍时，先在模拟器上截图做对比图，用户选定后再正式改。

## 等用户决定的

1. **卫星天空图的录制要不要也写 RINEX。** 现在只录摘要 CSV，RINEX 只在 GNSS 原始观测量页。
2. **键盘弹出时整页被往上推**，标题栏钻到状态栏下面（频闪仪转速、颜色发生器 HEX、手电摩尔斯码几个输入框）。改法是全局改键盘模式，会影响所有带输入框的页面，要带真实键盘逐页看，所以一直没动。
3. **对话框和说明卡要不要加遮罩。** 现在都没有，深色对话框叠在深色提示条上时分不清层次。
4. **要不要在 Pixel 上跑帧率基准。** 需要手机解锁，约半小时，会用基准版覆盖手机上的应用；默认不替用户授予权限。在 Mac 上还要先解决上面说的 `tools/perf/` 脚本。
5. **桌面图标的颜色。** 换配色时没有动，还是原来的深底配绿色。

## 做了但用户还没表态的判断

实现时替用户拿的主意，当时列给用户看过，没有收到反对，也没有明确同意。

- **计步**只在页面开着时计数，所以没有今日总步数、逐小时、本周日均，换成了本次计数和每分钟柱状图。
- **UWB**：系统不提供发现附近设备的能力，改成两台手机互输配对码。
- **红外**：载波离手机公布的频点不超过 2% 时，挪到那个频点再发，页面写明挪了多少。
- **权限**：蜂窝信号只要精确位置，不要电话状态；Wi-Fi RTT 加了 Android 13 起需要的附近 Wi-Fi 设备权限。
- **测光表**的主按钮是「录制」，「压暗屏幕测量」在次要位置。
- **噪声 / 扫频**导出固定 60 秒的 WAV。**轨迹**的 GPX 只有「分享」，没有「另存」。
- **蓝牙数据源的记录**只写每秒摘要，不写任何设备的地址和名称。**蜂窝**的记录不写小区身份。
- **RINEX**：后缀用 `.obs`；摘要 CSV 和 RINEX 同时保留；GLONASS 里只有频道号、没有卫星号的观测量跳过；接收机钟差的修正方向按 Android 文档的写法做，没有用真机数据对过。
- **深色块的底色**比用户在手机上试用时的那一版深一档（`#41517C`），为的是分类色的小字在上面达到 4.5:1。这一条用户看过后明确说可以。

## 还没验证的

真机上要确认的清单在 README 的「已知限制」里。另外：

- 蓝牙扫描、GATT、NFC、USB、红外、AR、UWB、RTT 这些页面在模拟器上只走过「没有硬件」的状态，最近三轮改动效、阴影、配色之后也没有在真机上逐页看过。
- 节拍器运行中、扫频播放中的画面没有逐帧检查。
- 帧率基准在换动效之后没有重跑，`performance.md` 里「现在的数字」是之前的。

## 走查时记下、没有改的小问题

是全部功能做完那一轮走查留下的，之后没有逐条复查，有的可能已经顺带改掉了，动手前先确认还在不在。

- **共用组件**：工具卡的说明在大字号下从词中间折行；说明卡正文末尾偶尔剩一个字单独成行；大读数没有值时「—」显示成一根很粗的横条；可横向滚动的选项排右边没有「还能滚」的提示。
- **记录**：「变了才报」的数据源，曲线画成斜线而不是台阶；改名超过 60 个字会被静默截断；录制按钮写「00:04」而已保存条写「0:10」，格式不统一。
- **单个页面**：搜索结果行在大字号下行高不齐；蓝牙扫描没有权限时有一个禁用的「停止扫描」；太阳曲线在极夜时不画；水平仪面朝下时提示「手机太陡了」；频谱页第一屏的「平均」卡被底部按钮挡住一部分；校表仪没有读数时显示「摆幅 —° · 偏振 — ms」；颜色发生器的亮度卡没有标题；电池页没有电量低的提示。
- **要用户确认是否符合预期**：有麦克风权限时，首页「数据源」页签的麦克风行在实时取电平，所以状态栏的麦克风指示一直亮着。
