# AGENTS.md

仓库面向智能体的精简工作指引。类型检查、Gradle 守卫和单元测试（`app/src/test/java/dev/toolbox/rules/`、`ToolCatalogTest`、`RoutesTest`、`CatalogSearchTest`、`ContrastTest`、`VibrationSensitivityTest`）已经自动强制的规则不再重复，此处仅保留无法靠静态检查捕捉的工程与设计判断。

## 流程与边界

- **中文交流与代码注释**：面向用户回复、界面文案与 KDoc / 代码注释用中文；Git 提交信息用英文（一行祈使句标题 + 空行 + 解释原因的段落），**不加任何署名行**，作者邮箱保持仓库本地的 GitHub noreply 配置。
- **只做本地提交与合并门禁**：每个新功能或改动一律在**独立分支**开发；**未经用户明确验收确认，绝不合入 `main`**。除非用户明确要求，不执行 `git push`、不开 PR。公开仓库绝不引用外部私有设计文档或个人设备信息。
- **构建与验证**：同一时刻只跑一个 Gradle 构建；不要执行 `gradlew --stop`；提交前跑完整检查 `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`（Windows 用 `.\gradlew.bat`），保持 **0 编译警告**（检查日志无 `w:`，但**不要**开启 `allWarningsAsErrors`）和 lint 零新增警告。仅改字符串资源后跑单测或截图要加 `--rerun`。
- **模块边界**：改 `core/`、`AndroidManifest.xml`、`gradle/libs.versions.toml` 或公共字符串前先确认影响范围；不引入 DI 框架、Room / DataStore / SQLite 或 Mock 库。
- **真机测试归用户，交付附手测清单**：智能体只保证代码、纯 JVM 单测、编译/lint 零告警与必要时的 JVM 静态截图自检，**绝不宣称已在真机验证**；每次交付附 3–5 步真机手测清单（`docs/screenshots.md` 与模拟器均不等同真机验证），由用户在真机测完拍板。不要替用户接受第三方工具/SDK 许可，不要操作用户手机权限或设置。

## 数据、线程与录制判断

- **纯 Kotlin 可测性**：`app/src/test` 是纯 JVM JUnit 4（无 Robolectric、无 `org.json`）；把算法、格式化和状态归约写成不依赖 `android.*` 的纯类/纯函数，ViewModel 依赖通过接口或 `Flow` 注入。
- **时钟与回放**：数据源共享流为 `replay = 1`，开启单次测量或解码前按单调时间戳过滤旧读数；不要混减 `elapsedRealtimeNanos` 与 `System.nanoTime()`。
- **节拍与平滑**：每条读数都要吃的计算（峰值、FFT、录制、平滑）放在 `perFrame()` / `smoothPerFrame()` **之前**并 `flowOn(Dispatchers.Default)`；高频页用 `collectAsStateWhenSettled()`、图表用 `whenSettled()`，转场完成前保持与有数据时等大的占位。曲线、原始数据与统计值不做平滑；传感器驱动的仪表几何只在 `Canvas` / `drawBehind` / `graphicsLayer` 绘制阶段读取，不要在 One Euro 轨迹上再叠 `animate*AsState`。
- **实时音频与相机**：`AudioGenerator.render()` 运行在音频线程，必须零堆分配、无锁、无 IO、无日志，并保持相位连续；相机 `FrameAnalyzer` 不能把 `CameraFrame` 或其缓冲区传出 `analyze()`，且同一页面不同时持有 `rememberCameraSession` 与 `TorchController`。
- **录制**：只录未经平滑的原始量（高频数据做摘要，保持 ≤ 100 行/秒）；「变了才报」的源开始录制时先补一行当前读数；会改变数据含义的设置（单位、计权、量程、零点）在录制期间禁用或作为列一并录下；数据源中断时调 `recorder.stop(StopCause.SOURCE_LOST)`。
- **交通卡红线**：只读卡片公开数据、不用任何密钥、不写卡、数据仅驻留内存；严禁照抄 GPL 项目的代码或测试向量。

## 界面、文案与触感判断

- **页面结构**：`XxxRoute` 绑 ViewModel / 权限 / 生命周期，`XxxScreen` 无状态并配 `@Preview`（至少覆盖正常、等待、无权限/不支持、出错与 `360 dp, fontScale = 1.3f` 窄屏大字）。权限提示、不支持、出错与读数都在顶部主读数区（`InstrumentPanel` / `InstrumentStage`）就地切换，`PanelSwap` / `AnimatedContent` 的 key 只按状态种类取、绝不按实时读数取；页面只用所属分类的一种主题色，不在主读数区堆叠多余状态标签。
- **数字与排版**：所有读数走 `NumericText` / `HeroReading` / `ReadingCard`（长十六进制或 UUID 用可换行 `Text`）；数字格式化一律 `Locale.ROOT`、负号用 U+2212 `−`、无读数用 `R.string.value_missing`（「—」）。短标题/标签用 `headingLineBreak()`（正文不用）；数字与单位间用 `\u00A0`、正文末词防孤字用 `\u2060`（始终写转义）。窄屏并排易挤的横排用 `FlowRow`，并排卡片用 `ReadingCardRow`，`ToolActionRow` 有无次按钮共用同一调用点以保留过渡。
- **文案与无障碍**：中文文案简短直白、陈述事实，不感叹不卖萌；大读数、图表和整行列表配整句 `contentDescription`，纯装饰图形用 `clearAndSetSemantics {}`，自绘可点击元素保证 ≥ 48 dp 触控区。
- **触感与亮屏**：触感只标「状态变化」（`ToggleHaptic` / `TransitionHaptic`）或「有意义的到位」（`ArrivalDetector` + `ArrivalHaptic`），普通点击不振、不叠在系统/共用控件或马达功能上；`KeepScreenOn(enabled)` 仅在测量/发声/录制进行中开启，不整页常亮。
- **模糊与渐变过渡**（`ScrollEdge` 踩过的坑）：① 带 `RenderEffect` 模糊的图层输出会比图层大一圈，画时要 `clipRect` 裁回，否则溢到状态栏；② 分段拼接的渐变/遮罩曲线在接缝处值**和坡度**都要连续，坡度突变或中间停平都会被看成一条亮线或一层雾（马赫带），图层的渐变色标也要够密；③ 系统和 Compose 的模糊半径不到 1 像素时完全不模糊、一到 1 像素就跳一档，起步处要把模糊图交叉淡入到原图上；④ 模糊要先于盖色出现，不然半透明底色里没模糊的内容反而显得清楚。调这类视觉参数先按着色器算法离线逐行模拟、量用户截图的像素找原因，再改代码，不凭感觉一档档试。
