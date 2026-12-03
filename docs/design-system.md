# 设计系统

给写各屏界面的人看的速查。代码在 `app/src/main/java/dev/toolbox/ui/theme` 和 `ui/components`，每个组件文件底部都有 `@Preview`。debug 包另有一个桌面图标「工具箱 · 组件」，把所有颜色、字体、组件摆在一页上，可以在设备上和原型对照。

## 规则

- **只用主题里的值。** 颜色、圆角、字号都从 `ToolboxTheme` 取，不在页面里写色值或 `RoundedCornerShape(…)`。
- **不用阴影、渐变、描边。** 层次只靠色块。不要用 Material 的 `Card`（自带阴影）、`OutlinedButton` 之类。
- **可点击区域 ≥ 48 dp。** 自己做可点的东西时，用 `Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)` 或 `minimumInteractiveComponentSize()`。
- **读数一律用 `NumericText` / `HeroReading` / `ReadingCard`**，不要用 `Text` 直接显示数字：它们负责等宽数字、放不下时自动缩小、按原型收紧行高。
- **文字全部从 `strings.xml` 取。** 组件只收参数，不带文案。
- **窄屏（360 dp）和最大字体下不能截断、不能重叠。** 页面内容放进 `ToolScaffold`（会滚动）；文字允许换行，不要给文字容器写死高度，用 `heightIn(min = …)`。并排的卡片放进 `ReadingCardRow`，它保证等宽等高。
- **整个界面包在 `ToolboxTheme { }` 里。**

## 主题

```kotlin
ToolboxTheme.colors       // ToolboxColors
ToolboxTheme.categories   // CategoryColors：light / sound / motion / size / position / wireless / device
ToolboxTheme.typography   // ToolboxTypography
ToolboxTheme.shapes       // ToolboxShapes
ToolboxTheme.motion       // ToolboxMotion
ToolboxDimens.ScreenPadding / SectionGap / GridGap / PanelPadding / MinTouchTarget / ActionButtonHeight
```

### 颜色

| 名称 | 色值 | 用途 |
| --- | --- | --- |
| `background` | `#F2F4F7` | 页面底色 |
| `card` | `#FFFFFF` | 白卡片、圆形按钮、次要按钮 |
| `ink` | `#14181F` | 文字和图形；深色卡片、主按钮、选中的分段 |
| `inkSecondary` | `#4A5464` | 次要文字（浅底上） |
| `onInk` | `#FFFFFF` | 深底上的文字 |
| `onInkSecondary` | `#C8D0DA` | 深底上的次要文字 |
| `track` | `#E1E6EC` | 分段切换底槽、浅灰标签、不可用按钮底 |
| `alert` / `onAlert` | `#CE2C31` / 白 | 只用于警示和录制中 |
| `meterOff` / `guide` / `scaleTrack` | ink 16% / 22% / 18% | 分类色上的未亮刻度、参考环和十字线、刻度条底轨（只画图形，不做文字） |
| `barInactive` | `#B8C2CE` | 白卡片上未激活的柱子 |
| `dimBackground` / `dimReading` / `dimHint` | 黑 / `#C9A227` / `#8A8F98` | 测光表压暗模式 |

分类色是 `CategoryColor(container, onContainerSecondary)`，`content` 固定是 ink。工具页的主读数区用所属分类的 `container`；色块上的次要文字（物理参照、副标题、刻度数字）用 `onContainerSecondary`；在深色底上（说明卡）直接用 `container` 当强调色。框架里的分类枚举通过 `ui/CategoryStyle.kt` 映射到这七个属性：用 `Category.color` 或 `DataSourceId.color` 取，不要自己写 `when`。

| 分类 | container | onContainerSecondary |
| --- | --- | --- |
| `light` 光与色 | `#FFD23F` | `#3D3206` |
| `sound` 声音 | `#FF8A65` | `#47190B` |
| `motion` 运动与振动 | `#B9A7FF` | `#251A57` |
| `size` 尺寸与角度 | `#7EE0B8` | `#0D3B28` |
| `position` 位置与导航 | `#7CC4FF` | `#0B2F4D` |
| `wireless` 无线信号 | `#FF9ECF` | `#4D0F30` |
| `device` 设备本体 | `#CBD5E1` | `#1F2937` |

所有定义的文字 / 底色组合都 ≥ 4.5:1，最低的是 `onAlert` 在 `alert` 上 5.2:1，各值写在 `Color.kt` 的注释里。原型里的组合全部达标，没有改色。

### 圆角

`stage` 44（正方形仪表区）、`panel` 36（分类色主读数区）、`sheet` 32（说明卡）、`tile` 28（分类色块、白色大卡片）、`card` 22（读数卡、小卡片）、`row` 18（数据源列表行）、`pill` 全圆（按钮、分段、标签）、`pillActive` 20（主按钮「进行中」的形状）。

### 字体

界面文字用系统字体，读数用 Space Grotesk（`res/font/space_grotesk.ttf`，可变字体，许可证 `licenses/SpaceGrotesk-OFL.txt`），开 `tnum` 等宽数字。

| 样式 | 规格 | 用在 |
| --- | --- | --- |
| `displayTitle` | 34 / 800 | 首页「工具箱」、分类页标题 |
| `pageTitle` | 20 / 800 | 工具页顶栏标题 |
| `tileTitle` | 19 / 800 | 分类色块名称 |
| `sheetTitle` | 18 / 800 | 说明卡标题 |
| `primaryButton` | 17 / 800 | 主操作按钮 |
| `cardTitle` | 16 / 800 | 白色大卡片标题、分类页工具名、指南针方位名 |
| `secondaryButton` | 15 / 800 | 次要按钮、分栏标题 |
| `segment` | 15 / 700 | 分段切换、数据源名称 |
| `body` | 14 / 400，行高 1.5 | 说明卡正文 |
| `bodyStrong` | 14 / 700 | 主读数区的物理参照 |
| `note` | 13 / 400，行高 1.5 | 白卡片里的说明 |
| `sectionLabel` | 13 / 700 | 小节标签、面包屑 |
| `label` | 12 / 600 | 读数卡标签、单位、副标题 |
| `chip` | 12 / 700 | 状态标签 |
| `tag` | 11 / 700 | 浅灰小标签 |
| `unitLarge` | 24 / 800 | 主读数的单位 |
| `readingDim` | 120 / 700 | 压暗模式读数 |
| `readingHero` | 104 / 700 | 主读数 |
| `readingDial` | 76 / 700 | 表盘中心读数 |
| `readingLarge` | 64 / 700 | 较小的主读数（数据源详情页） |
| `readingCardLarge` | 30 / 700 | 水平仪读数卡、快门值 |
| `readingCard` | 28 / 700 | 读数卡、首页常用读数 |
| `readingStat` | 24 / 700 | 最小 / 平均 / 最大 |
| `readingRow` | 18 / 700 | 数据源列表读数 |
| `numericLabel` | 14 / 700 | 行内数字（「EV 7.0」） |
| `numericCaption` | 12 / 500 | 角落里的数字说明（「峰值 1.2 kHz」） |
| `numericAxis` | 11 / 500 | 坐标轴刻度 |

负号用 `−`（U+2212），和原型一致。

## 动效

三类，规格都在 `ToolboxTheme.motion`：

| 类别 | 规格 | 用在 |
| --- | --- | --- |
| 控件 | `control()` 280 ms 回弹；`morph()` 350 ms 回弹；`controlColor()` 250 ms | 按下缩放、标签切换、按钮变形和变色 |
| 弹出 | `sheetEnter()` / `sheetExit()`；`fadeEnter()` / `fadeExit()` | 说明卡、压暗模式 |
| 状态 | `stateChange()` 350 ms；`stateEmphasis()` 400 ms 强回弹 | 整块换色（水平仪调平反色）、中心环放大 |
| 读数 | `readingFollow()` 90 ms 匀速；`readingSettle()` 130 ms 缓出，都不回弹 | 气泡、表盘角度；频谱柱、电平条、游标 |
| 环境 | `rememberLoopProgress(periodMillis)` + `pingPong(progress, phase)` | 首页色块上的循环小图形、实时红点 |

回弹曲线是原型的 `cubic-bezier(.34, 1.56, .64, 1)`，见 `ToolboxEasing`。读数动画不加回弹（原型里电平条的高亮段有回弹，按 PRD 去掉了）。

```kotlin
val bg by animateColorAsState(target, ToolboxTheme.motion.controlColor())
val angle by animateFloatAsState(heading, ToolboxTheme.motion.readingFollow())
```

指南针这类角度要自己处理 0° / 360° 交界（取最短路径），规格不管这个。每秒几十次的读数（气泡位置、表盘角度）在绘制阶段读：在 `Canvas` / `graphicsLayer { }` / `Modifier.offset { }` 的 lambda 里读 State，避免整屏重组。

### 减少动态效果

系统关闭动画（开发者选项的「Animator 时长缩放」设为关，或无障碍的「移除动画」，表现为 `animator_duration_scale = 0`）时，app 里所有动画都关掉。实现方式：

- `ToolboxTheme` 读这个设置并监听变化（不用重启页面），结果放进 `ToolboxTheme.motion.reduced`（也可读 `LocalReducedMotion`）。
- `ToolboxTheme.motion` 的每个规格在 reduced 时都返回 `snap()` 或 `EnterTransition.None` / `ExitTransition.None`，所以 **只要用这些规格，就自动正确**。
- `rememberLoopProgress` 在 reduced 时返回 `null`，调用方画静止的样子（原型里不加 transform 的初始状态）。七个分类小图形和 `LiveDot` 已经这样处理。
- 按下缩放在 reduced 时不做过渡：按住时直接显示缩小后的样子。

不要直接写 `tween(…)`、`spring()`、`rememberInfiniteTransition()`、不带规格的 `AnimatedVisibility` / `animateContentSize()`；需要别的时长时在 `ToolboxMotion` 里加一个，或者自己判断 `ToolboxTheme.motion.reduced`。

## 组件

一行一个，参数详见代码里的 KDoc。

| 组件 | 说明 |
| --- | --- |
| `Modifier.pressable(enabled, role, onClickLabel, interactionSource, onClick)` | 可点击 + 按下缩放 0.94 并回弹。放在修饰符链前面（背景、裁剪之前），整块一起缩 |
| `Modifier.pressScale(interactionSource)` | 只加缩放反馈，点击由别处处理 |
| `PressScaleIndication` | 主题已把它设为默认 `LocalIndication`，普通 `clickable` 也是缩放反馈，没有水波纹 |
| `CircleIconButton(icon, onClick, contentDescription, …, containerColor, contentColor, enabled, size = 48.dp)` | 圆形图标按钮；`size` < 48 时点击区仍补到 48 |
| `BackButton` / `InfoButton` / `SearchButton(onClick, contentDescription)` | 顶栏的三种按钮 |
| `ToolboxIcons.Back / Search / Info / Close` | 矢量图标，不依赖图标库 |
| `SegmentedToggle(labels, selectedIndex, onSelect, modifier, disabledIndices)` | 工具 / 数据源、磁北 / 真北 |
| `NumericText(text, modifier, style, color, textAlign, minFontSize, autoShrink)` | 单行读数，放不下自动缩小。只按宽度缩小：量文字时不受父布局的高度上限影响，放进固定高度的格子里也不会越缩越小 |
| `HeroReading(value, unit, modifier, style = readingHero, color)` | 大读数 + 单位，基线对齐 |
| `ReadingCard(label, value, modifier, dark, size, numeric, caption, onClick)` | 读数卡，白 / 深两种；`size` 是 `ReadingCardSize.Small/Medium/Large`（24/28/30） |
| `ReadingCardRow(modifier, spacing) { … }` | 一排等宽等高的卡片（读数卡、分类色块都可以）。高度按每格实际测量的最高值，不靠固有高度，所以格子里有 `FlowRow`、会换行的文字也不会被裁。水平仪、测光表、指南针以前用的绕路件 `EqualHeightCardRow` 已删除 |
| `StatusChip(text, modifier, tone)` | 状态标签：`ChipTone.Ink`（深）、`Alert`（红）、`Track`（浅灰小号） |
| `StatusChip(text, containerColor, contentColor, modifier)` | 自定颜色，颜色变化有过渡（水平仪反色） |
| `InstrumentPanel(containerColor, modifier, contentPadding, verticalArrangement) { … }` | 分类色主读数区，圆角 36 |
| `InstrumentStage(containerColor, modifier) { … }` | 正方形仪表区，圆角 44，内容居中叠放并裁切 |
| `PrimaryActionButton(text, onClick, modifier, active, activeContainerColor, activeContentColor, recordDot, enabled)` | 60 dp 主按钮；`active` 时圆角 30 → 20 并换色 |
| `SecondaryActionButton(text, onClick, modifier, enabled)` | 60 dp 白色次要按钮 |
| `ToolActionRow(primary, modifier, secondary)` | 工具页底部的主 + 次按钮行 |
| `ToolTopBar(title, onBack, backContentDescription, modifier, onInfo, infoContentDescription, titleStyle, titleColor)` | 返回 / 标题 / 说明卡按钮 |
| `ToolScaffold(title, onBack, backContentDescription, modifier, onInfo, infoContentDescription, bottomBar, overlay) { … }` | 工具页骨架：safe drawing 避让、20 留白、内容可滚动、底部操作行固定、`overlay` 放浮层 |
| `InfoSheet(visible, onDismiss, accentColor, title, closeContentDescription, rows, modifier)` | 说明卡；`rows` 是四个 `InfoSheetRow(label, text)`，顺序 能测什么 / 范围 / 误差 / 何时失灵。项目名一栏按最长的项目名定宽，不折行；窄屏大字下这一栏要超过三成宽度时，改成项目名在上、内容在下 |
| `SectionLabel(text, modifier, live)` | 13 sp 小节标签，`live` 时前面有闪烁红点 |
| `SectionTitle(text, modifier, tag)` | 15 sp 分栏标题 + 浅灰小标签 |
| `LiveDot(modifier, color)` | 闪烁的实时红点 |
| `CategoryTile(title, subtitle, color, onClick, modifier, wide) { glyph }` | 首页分类色块（方案 A：最低 92 dp），`wide` 是横跨两列的矮色块（68 dp） |
| `PermissionPrompt(state, rationale, onAction, modifier, containerColor)`（`core/permission`） | 权限提示，占主读数区的位置；`containerColor` 传所属分类色，和主读数区一致 |
| `PulseDotGlyph` / `EqualizerBarsGlyph` / `DriftingDotGlyph` / `SwayingAngleGlyph` / `CompassNeedleGlyph` / `SignalBarsGlyph` / `SpinningSquareGlyph` | 七个分类的循环小图形，依次对应 光与色 / 声音 / 运动 / 尺寸 / 位置 / 无线 / 设备。`EqualizerBarsGlyph(barCount = 5, barWidth = 8.dp, barGap = 5.dp, height = 52.dp)` 是分类页头部的大号版本 |

### 工具页的典型写法

```kotlin
var showInfo by rememberSaveable { mutableStateOf(false) }
val category = ToolboxTheme.categories.size
ToolScaffold(
    title = stringResource(R.string.level_title),
    onBack = onBack,
    backContentDescription = stringResource(R.string.back),
    onInfo = { showInfo = true },
    infoContentDescription = stringResource(R.string.show_info_card),
    bottomBar = {
        ToolActionRow(
            primary = {
                PrimaryActionButton(
                    text = …, onClick = onToggleHold, active = state.held,
                    activeContainerColor = category.container,
                    activeContentColor = ToolboxTheme.colors.ink,
                )
            },
            secondary = { SecondaryActionButton(stringResource(R.string.level_zero), onZero) },
        )
    },
    overlay = {
        InfoSheet(
            visible = showInfo, onDismiss = { showInfo = false },
            accentColor = category.container,
            title = stringResource(R.string.info_card), closeContentDescription = …,
            rows = infoRows,
        )
    },
) {
    InstrumentStage(if (state.flat) ToolboxTheme.colors.ink else category.container) { /* Canvas */ }
    ReadingCardRow {
        ReadingCard(stringResource(R.string.level_tilt), state.tiltText, dark = true, size = ReadingCardSize.Large)
        ReadingCard(…)
        ReadingCard(…)
    }
}
```

主读数区里「标签 + 物理参照」这种并排的一行，在最大字体下可能挤不下，用 `FlowRow` 让它换行。
