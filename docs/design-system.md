# 设计系统

给写各屏界面的人看的速查。代码在 `app/src/main/java/dev/toolbox/ui/theme` 和 `ui/components`，每个组件文件底部都有 `@Preview`。debug 包另有一个桌面图标「工具箱 · 组件」，把所有颜色、字体、组件摆在一页上，可以在设备上和原型对照。

## 规则

- **只用主题里的值。** 颜色、圆角、字号都从 `ToolboxTheme` 取，不在页面里写色值或 `RoundedCornerShape(…)`。
- **不用阴影、渐变、描边。** 层次只靠色块。不要用 Material 的 `Card`（自带阴影）、`OutlinedButton` 之类。例外只有两个，都由组件自己处理，页面不用管：
  浮在内容上方的元素（`ToolScaffold` 底部的操作按钮和录制状态条、首页的浮动导航栏）四周带一圈又宽又淡的 ink 色阴影（`Modifier.floatingHalo`：不往任何方向偏，沿着形状均匀晕开，模糊半径 19 dp、不透明度 0.15，贴着边只比底色暗 7% 左右，往外二十多 dp 淡到看不见，像一团雾托着元素，不是贴着边描一圈深色；不用 `Modifier.shadow` 那种光从上方打下来、影子往下偏的高度阴影。把浮动元素包进会淡入淡出或裁剪内容的容器（`AnimatedVisibility`、`AnimatedContent`）时，容器加 `Modifier.haloRoom()`、里面的内容加 `Modifier.insideHaloRoom()`，否则过渡中这圈阴影会被裁掉、过渡完才突然出现；容器的高度会展开、收起时，再把上方那一截的像素数传给 `expandEnter(fromHeight)` / `collapseExit(toHeight)`，版面才不会慢半拍）；滚动区顶边的过渡（`Modifier.scrollEdgeFade`，见下面「滚动区顶边」）是越往上越强的渐进模糊加一层底色，Android 11 及以下是一条底色到透明的渐变。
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
ToolboxDimens.ScreenPadding / SectionGap / SectionGapCompact / HomeSectionGap / GridGap / TileGap / PanelPadding / MinTouchTarget / ActionButtonHeight / BottomNavHeight / BottomNavClearance
```

### 颜色

| 名称 | 色值 | 用途 |
| --- | --- | --- |
| `background` | `#F4F2EE` | 页面底色（暖白） |
| `card` | `#FEFCF9` | 浅色卡片、圆形按钮、次要按钮 |
| `ink` | `#2A2E47` | 文字和图形（深靛蓝，不是黑）。不拿来铺大块的底 |
| `inkFill` | `#41517C` | 深色块的底：主按钮、选中的分段和导航项、深色卡片、说明卡、深色标签。比 ink 浅一档的灰蓝，铺成大块不发闷 |
| `inkSecondary` | `#57596F` | 次要文字（浅底上） |
| `onInk` | `#FFFFFF` | 深色块（inkFill）上的文字，7.8:1 |
| `onInkSecondary` | `#DBDDEB` | 深色块上的次要文字，5.8:1 |
| `track` | `#E5E3DD` | 分段切换底槽、浅灰标签、不可用按钮底 |
| `alert` / `onAlert` | `#C43F3E` / 白 | 只用于警示和录制中 |
| `meterOff` / `guide` / `scaleTrack` | ink 16% / 22% / 18% | 分类色上的未亮刻度、参考环和十字线、刻度条底轨（只画图形，不做文字） |
| `barInactive` | `#C1BDB5` | 卡片上未激活的柱子 |
| `dimBackground` / `dimReading` / `dimHint` | 黑 / `#C9A227` / `#8A8F98` | 测光表压暗模式 |
| `seriesX` / `seriesY` / `seriesZ` | `#C2410C` / `#1D6FD6` / `#15803D` | v2 曲线图的 X / Y / Z 三条细线，橙、蓝、绿，都是实线（合成值用 ink 粗线）。卡片上 5.1 / 4.8 / 4.9:1 |
| `referenceBand` | `#B8B4AA` | 参照刻度条上的「正常范围」带（只画图形，旁边有数字说明） |
| `viewfinder` / `onViewfinder` | `#35394D` / `#AEB0BE` | 相机取景框占位底色和上面的「相机画面」字（5.3:1） |
| `trackOnInk` | `#68769B` | 深色块上的底轨 |

**ink 和 inkFill 怎么分：** 写字、画线、画图标用 `ink`；一整块深色的底用 `inkFill`，上面的内容用 `onInk` / `onInkSecondary`。判断办法：这块颜色上面要不要放白字——要，就是 `inkFill`。

分类色是 `CategoryColor(container, onContainerSecondary)`，`content` 固定是 ink。工具页的主读数区用所属分类的 `container`；色块上的次要文字（物理参照、副标题、刻度数字）用 `onContainerSecondary`；在深色块上（说明卡）直接用 `container` 当强调色（在 inkFill 上 4.6–5.3:1）。七个色在同一档明度和彩度上，只有色相不同。框架里的分类枚举通过 `ui/CategoryStyle.kt` 映射到这七个属性：用 `Category.color` 或 `DataSourceId.color` 取，不要自己写 `when`。

| 分类 | container | onContainerSecondary |
| --- | --- | --- |
| `light` 光与色 | `#E8D397` | `#3D3206` |
| `sound` 声音 | `#EDBCAD` | `#47190B` |
| `motion` 运动与振动 | `#C9C2ED` | `#251A57` |
| `size` 尺寸与角度 | `#A5D6BF` | `#0D3B28` |
| `position` 位置与导航 | `#A9CEEE` | `#0B2F4D` |
| `wireless` 无线信号 | `#E8BACF` | `#4D0F30` |
| `device` 设备本体 | `#C3CAD1` | `#1F2937` |

所有定义的文字 / 底色组合都 ≥ 4.5:1（`ContrastTest` 里逐组检查），最低的是分类色在 inkFill 上当强调色（4.6:1），各值写在 `Color.kt` 的注释里。配色在 v3 整体调柔过：暖白底、深靛蓝文字、灰蓝深色块、拉到同一档的分类色，前后的色值对照在 `Color.kt` 末尾。

### 圆角

`stage` 44（正方形仪表区）、`panel` 36（分类色主读数区）、`sheet` 32（说明卡）、`dataPanel` 32（数据源详情页的白色读数区）、`viewfinder` 26（相机取景框）、`tile` 28（分类色块、白色大卡片）、`card` 22（读数卡、小卡片）、`row` 18（数据源列表行）、`swatch` 14（色块选择器）、`pill` 全圆（按钮、分段、标签）、`pillActive` 20（主按钮「进行中」的形状）。

圆角都是平滑（连续曲率）圆角，平滑度 0.6（Figma「圆角平滑」的 iOS 档），在 `ui/theme/SmoothCornerShape.kt`（形状 `SmoothCornerShape`，画布里用 `drawSmoothRoundRect` / `Path.addSmoothRoundRect`）；胶囊两端也是平滑端头（`pill` 是 `SmoothCapsuleShape`），正圆保持正圆。每个角沿水平边、沿竖直边的平滑度分开算，各自只受那条边一半长度的限制，所以胶囊的短边方向是两段圆弧在中点相接，长边方向照常平滑。正方形的圆形元素（圆形图标按钮、圆点）仍用 `CircleShape`。

间距：工具页块间距 `SectionGap` 14（v1 工具页），v2 的新页面（曝光、频闪、色彩、数据源详情）用 `SectionGapCompact` 12，通过 `ToolScaffold(sectionGap = …)` 传；分类页工具卡间距 `TileGap` 8；首页 `HomeSectionGap` 18。有底部导航栏的页面，滚动内容底部要留 `BottomNavClearance` 88。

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
| `labelSmall` | 11 / 600 | 坐标轴说明、键值格里的键 |
| `navLabel` | 14 / 800 | 底部导航栏 |
| `pillButton` | 13 / 800 | 药丸、小按钮、选项组 |
| `unitMedium` | 18 / 800 | `readingLarge` 旁的单位 |
| `unitLarge` | 24 / 800 | 主读数的单位 |
| `readingDim` | 120 / 700 | 压暗模式读数 |
| `readingHero` | 104 / 700 | 主读数 |
| `readingPanel` / `readingPanelCompact` | 96 / 80，字距 −3 | v2 分类色读数区（曝光的快门值、频闪的频率） |
| `readingDial` | 76 / 700 | 表盘中心读数 |
| `readingStepperLarge` | 72 / 700，行高 1.05 | 读数区里的步进器（频闪 Hz） |
| `readingLarge` | 64 / 700，字距 −2（v1 −1.5） | 较小的主读数（数据源详情页） |
| `readingHex` | 56 / 700 | 色彩侦测的 HEX |
| `readingStepper` | 44 / 700，行高 1.05 | 白卡片里的步进器 |
| `readingCardLarge` | 30 / 700 | 水平仪读数卡、快门值 |
| `readingCard` | 28 / 700 | 读数卡、首页常用读数 |
| `readingStat` | 24 / 700 | 最小 / 平均 / 最大 |
| `readingRow` | 18 / 700 | 数据源列表读数 |
| `numericLabel` | 14 / 700 | 行内数字（「EV 7.0」） |
| `readingInline` | 16 / 700 | 三轴读数（X / Y / Z） |
| `numericCaption` | 12 / 500 | 角落里的数字说明（「峰值 1.2 kHz」） |
| `numericAxis` | 11 / 500 | 坐标轴刻度 |

负号用 `−`（U+2212），和原型一致。

**标题类文字的换行**：`TextStyle.headingLineBreak()`（`Type.kt`）给样式加上 `LineBreak.Heading`，换行时各行长度尽量平均，
大字体下不会只剩一个字落到下一行（「无线信 / 号」变成「无线 / 信号」）。按词组、宽松断行两项 API 33 起才有，更早的系统只用平均分行（minSdk 29 起都支持）。
组件里的标题、名称、短标签都已经用上：`CategoryTile` / `CategoryBanner` 的名称和副标题、`ToolTile` 的名称、说明和「· 实时」那一行、
`SectionLabel`、`SectionTitle`、`Tag`、药丸、`ChartCard` 和 `InfoSheet` 的标题、`EmptyState` 标题、`RecordRow` 标题、`DataSourceRow` 名称、
`ReadingCard` 的标签和说明、`ToolTopBar` 标题、录制状态条里的几行字。页面里自己写的标题也可以用；正文段落不要用，平均分行会让每一行都短一截。

**不该拆开的字**：数字和单位（「5500 K」「0.016 Wh」「100 ms」）、「数字 × 数字」之间用不换行空格 U+00A0；
正文最后一个词不想被拆成「…清 / 零。」时在两个字之间放词连接符 U+2060；带连字符的名称（「CDC-ACM」）在连字符后面放 U+2060。
一律写成转义，不写看不见的字面字符：XML 里 ` `、`⁠`，Kotlin 里 `' '`、`"⁠"`。
拼出来的文字（时间、文件大小）在代码里把空格换掉，例如记录列表的 `RecordDetails.noBreak`；
中文标题要整词不拆时用 `RecordDetails.keepWordsTogether`（只在空格处换行）。

## 动效

规格都在 `ToolboxTheme.motion`（`ui/theme/Motion.kt`），页面转场在 `ui/theme/Transitions.kt`：

| 类别 | 规格 | 用在 |
| --- | --- | --- |
| 控件 | `pressDown()` / `pressRelease()` 弹簧；`control()` 弹簧轻回弹；`morph()` 弹簧回弹；`controlColor()` 150 ms | 按下缩放、标签切换、按钮变形和变色 |
| 弹出 | `sheetEnter()` / `sheetExit()` / `sheetSettle()` 弹簧；`fadeEnter()` / `fadeExit()` | 说明卡（可往下拖着关）、压暗模式 |
| 状态 | `stateChange()` 250 ms；`stateEmphasis()` 弹簧强回弹 | 整块换色（水平仪调平反色）、中心环放大 |
| 读数图形 | `rememberTrajectoryValue { … }` 按显示帧求平滑轨迹 | 水平仪气泡、指南针表盘、测光表游标 |
| 读数过渡 | `readingSettle()` 130 ms 缓出；`readingFollow()` 90 ms 匀速，都不回弹 | 频谱柱、电平条；不经过平滑、偶尔跳一下的值 |
| 版面变化 | `contentSwap()` 先淡出再淡入；`swapOver()` 新的盖在旧的上面淡入（两块底色相同时用，中间不闪页面底色）；`expandEnter()` / `collapseExit()` 展开、收起高度并淡入淡出；`layoutChange()` 不回弹的弹簧 | 同一位置换内容（加载 → 列表、权限提示 → 读数区）；插进版面的提示条、状态条；`animateContentSize`。页面里一般不直接写，用 `ui/components/ContentMotion.kt` 的 `PanelSwap`（主读数区按种类换内容）、`FollowedBy` / `ExpandingBelow`（可有可无的一块连同间距一起展开，外层 `spacedBy` 的间距不会跳） |
| 列表 | `Modifier.motionItem(scope, motion)`（LazyColumn 的项）、`motionSwapItem`（一块换成另一块时错开淡出淡入）、`MotionRow`（非 Lazy 的行），都在 `ui/components/ListMotion.kt`；规格是 `itemPlacement()` / `itemFade()` / `boundsChange()` | 项增删时淡入淡出、其余项滑动补位。每秒都在重排的列表先让顺序稳定，再加动画 |
| 环境 | `rememberLoopProgress(periodMillis)` + `pingPong(progress, phase)` | 首页色块上的循环小图形、实时红点 |
| 页面 | 卡片 → 页面的容器变换（`Modifier.sharedCard(路由, 形状)`）；找不到卡片时整屏横滑；晚到的内容（相机画面）150 ms 淡入 | 打开、关闭工具页、分类页、数据源页；返回只走系统返回手势，页面不跟手 |

**控件用弹簧，不用固定时长的补间。** 弹簧被打断时带着当前速度转向新目标：连点、按下马上松开、拖到一半松手都不会顿一下再从零速度起步。
参数在 `ToolboxSprings`：按下是硬弹簧、不回弹（手指一碰就缩下去）；松开、选中块滑动、说明卡升起带一点回弹；颜色不回弹，用 150 ms 的短补间。
原型的回弹曲线（`cubic-bezier(.34, 1.56, .64, 1)` 等）对应到这些弹簧上，不再直接使用。读数动画不加回弹（原型里电平条的高亮段有回弹，按 PRD 去掉了）。

```kotlin
val bg by animateColorAsState(target, ToolboxTheme.motion.controlColor())
val radius by animateDpAsState(target, ToolboxTheme.motion.morph())
val bubble = rememberTrajectoryValue { state.value.bubble }   // 在 Canvas / graphicsLayer 里读 bubble.value
```

气泡、表盘、游标这类传感器驱动的图形不要再套 `animate*AsState`：ViewModel 给的是平滑后的轨迹（One Euro 滤波），`rememberTrajectoryValue`
在每个显示帧上求值，120 Hz 屏幕上每帧都动，又不比数据多一点滞后；再加一层过渡只会让指针落后于手。
指南针这类角度要自己处理 0° / 360° 交界（取最短路径）。每帧变化的值都在绘制阶段读：在 `Canvas` / `graphicsLayer { }` / `Modifier.offset { }` 的 lambda 里读 State，避免整屏重组。

### 选中块

分段切换、选项组、横向滚动的选项组、底部页签的选中项是一块在各格下面滑动的深色胶囊（`SegmentedToggle.kt` 里的 `SegmentIndicatorState`，几何是纯函数 `SegmentTrack`，有单元测试）：

- **滑**：点另一格，选中块用 `control()` 弹簧滑过去，宽度在两格之间渐变（各格宽度按量出来的胶囊矩形走，不假设等宽）。连点、滑到一半又点别的，弹簧带着当前速度转向。
  文字（底栏连同图标）颜色按选中块盖住这一格的比例在深字和白字之间插值，所以白字总是落在深色块上。位置、宽度、文字颜色都在绘制阶段读，滑动期间不重组。
- **拖**（只有分段切换和选项组）：按住选中块横向拖，它跟着手指在首尾两格之间走，经过的格子文字跟着变白；松手按位置和速度（往前推 0.1 秒）吸到最近的可选的格，同一个弹簧、带着松手时的速度。
  **松手落位才回调 `onSelect`**，拖动途中不改设置。起手要按在选中块上，并且先走出触摸阈值、横向分量大于纵向才接管：竖着划照常滚动页面，没走出阈值就松手算轻点。
  别的格都不可选时（录制中锁住）不接管拖动，样子和点击都和以前一样；拖动时不会落在不可选的格上。屏幕边缘的系统返回手势归系统，不做排除区域。
- **触感**：轻点照旧（选中项真的变了才振一下 `SELECTION`）。拖动途中每越过一格振一下同一种（日志的 origin 是 `OptionGroup.drag` / `SegmentedToggle.drag`），松手落位不再振；只有甩出去落到了另一格才在松手时补一下。都走 `ToolboxHaptics`，录制中的安静规则照样生效。
- 第一次出现、格数变了、原来没有选中项：直接放在选中的格上。旋转、字体放大后重新排版：位置以格为单位，选中块自然在对的地方，不会飞过来。
- 横向滚动的选项组只滑不拖（那里横向手势是滚动）；选中块画在滚动的内容里，跟着内容走，滚出底槽的部分被裁掉。
- 按下选中的那一格时选中块和文字一起缩到 0.94（和以前整块胶囊缩放一样）。「减少动态效果」时直接到位，拖动照样能用、松手直接落位。

### 页面转场

- **从卡片打开**：点开的页面从那张卡片的位置和大小展开到整屏，圆角从卡片的圆角变成直角，页面按卡片宽度缩小后淡入、盖住卡片；关闭时收回卡片。
  卡片上加 `Modifier.sharedCard(Routes.tool(id), ToolboxTheme.shapes.card)`（放在修饰符链最前面，外边距之后），`ToolTile`、`CategoryTile`、
  `ReadingCard`、`DataSourceRow` 有现成的 `sharedKey` 参数。页面这一边由导航图统一处理，页面自己不用写。同一屏上不要有两张同键的卡片；
  不同页上可以有（例如首页的测光表实时卡片和分类页里的测光表磁贴）：每次转场只有展开或收起的那一页的键参与配对。
- **找不到卡片**（应用刚打开的第一页、配置变化后重建）：整屏横向滑动，下面那页错开四分之一并稍微压暗。临界阻尼弹簧，约 300 ms 走完。
- **返回**：只用系统的返回手势和返回键，不做预测性返回（清单里 `android:enableOnBackInvokedCallback="false"`）。
  手势进行中只有系统自己的返回箭头，页面不跟手；松手后才返回，页面照常收回卡片或横滑出去，和点左上角返回一样。
  页面里的 `BackHandler`（说明卡、首页回到第一个标签、测光表压暗、频闪仪、调色板）照常先拦截。
- **展开完之前不做重活**：转场期间页面只画「做完的样子」，相机、麦克风、实时读数、曲线都等转场停稳再开始（`rememberPageSettled()`，规则见 `docs/architecture.md`）。
  这段时间显示和完成后同样大小的占位：读数是「—」或上次的读数，曲线是空坐标格，取景框是 `CameraViewfinderPlaceholder`（取景框底色、正中一个淡淡的相机图形，
  不转圈、不写字）。真内容到了直接换上；相机画面第一帧出来后占位 150 ms 淡出（`PageMotion.contentFade`）。
  关闭时反过来：相机画面先被占位盖回去（150 ms），收起途中不分析、不重组，等页面离开组合再释放相机。
- 刷新率：`MainActivity` 在屏幕低于 120 Hz 时申请当前分辨率下不超过 120 Hz 的最高档（`PREFERRED_DISPLAY_HZ`），转场和按下反馈按屏幕帧率画；
  读数刷新仍是 60 / 10 Hz（`MAX_REFRESH_HZ` / `LIST_REFRESH_HZ`）。

### 减少动态效果

系统关闭动画（开发者选项的「Animator 时长缩放」设为关，或无障碍的「移除动画」，表现为 `animator_duration_scale = 0`）时，app 里所有动画都关掉。实现方式：

- `ToolboxTheme` 读这个设置并监听变化（不用重启页面），结果放进 `ToolboxTheme.motion.reduced`（也可读 `LocalReducedMotion`）。
- `ToolboxTheme.motion` 的每个规格在 reduced 时都返回 `snap()` 或 `EnterTransition.None` / `ExitTransition.None`，所以 **只要用这些规格，就自动正确**。
- `rememberLoopProgress` 在 reduced 时返回 `null`，调用方画静止的样子（原型里不加 transform 的初始状态）。七个分类小图形和 `LiveDot` 已经这样处理。
- 按下缩放在 reduced 时不做过渡：按住时直接显示缩小后的样子。
- 页面转场在 reduced 时没有动画（直接换页），卡片的 `sharedCard` 也不生效，页面一出来就算展开完（相机、读数立即开始），相机画面直接出现不淡入；
  说明卡照样能往下拖着关，只是松手后直接到位。

不要直接写 `tween(…)`、`spring()`、`rememberInfiniteTransition()`、不带规格的 `AnimatedVisibility` / `animateContentSize()`；需要别的时长时在 `ToolboxMotion` 里加一个，或者自己判断 `ToolboxTheme.motion.reduced`。

## 触感

很轻的触感让同样的动画显得「有分量」。代码在 `ui/haptics/`，入口是 `ToolboxTheme.haptics`（`LocalToolboxHaptics`），由 `ToolboxTheme` 提供，预览里是空实现。

**触感标记的是「状态变了」和「到位了」，不是「点到了」。** 普通按钮的普通点击不振；振的是选中项变了、开关变了、一件事开始或结束了、读数走到了一个有意义的位置。宁少勿多。

### 分几种

按含义分（`HapticKind`），不按系统常量分。只用系统定义的触感（Compose 的 `HapticFeedbackType`，经 `View.performHapticFeedback` 发出），跟随系统的触感开关和强度，不申请 `VIBRATE`，不自己写波形。系统关了触感、设备没有马达时什么都不发生。「减少动态效果」和触感无关。

| 种类 | 系统触感（最低 API；更低的系统由 AndroidX 换成） | 用在 |
| --- | --- | --- |
| `SELECTION` | SegmentTick（34；CONTEXT_CLICK） | 分段切换、选项组、横向滚动的选项组、色块、底部页签：选中项**真的变了**才振，点已选中的、页面没接受的都不振 |
| `TOGGLE_ON` / `TOGGLE_OFF` | ToggleOn / ToggleOff（34；CONTEXT_CLICK / CLOCK_TICK） | 手电亮 / 灭、频闪开始 / 停止、音调和噪声开始 / 停止（`ToggleHaptic(on, origin)`，按状态出，没开成不振，退到后台自动停下不振） |
| `CONFIRM` | Confirm（30；VIRTUAL_KEY） | 录制开始、录制保存；记录另存好了、删掉了；NFC 写成了；GATT 连上了 |
| `REJECT` | Reject（30；LONG_PRESS） | 录制到上限、数据源断了、出错；记录的保存、分享、改名、删除没成；NFC 没读出来、没写成；GATT 没连上、掉线（用户自己断开的不振） |
| `ARRIVE` | GestureThresholdActivate（34；CONTEXT_CLICK） | 水平仪调平、指南针指北、量角器到整 90° |
| `STEP` | SegmentFrequentTick（34；CLOCK_TICK） | 步进器每走一格（值真的变了才振，最密 50 ms 一下） |

拖动开始 / 落位、长按这两种这一版没有用到（没有长按操作；说明卡往下拖不加），所以没有设。需要时先看能不能归进已有的一种。

### 测量工具的安静规则

马达一动，加速度计、陀螺仪都能测到，麦克风能听到，磁力计也可能受线圈电流影响。**触感不能污染读数**：

- 哪些页面「敏感」从目录推出来，不手写名单：`VibrationSensitivity`（`core/catalog`）。工具看 `Tool.sources` 里有没有会被振动污染的数据源（加速度计、陀螺仪、磁力计、麦克风以及由它们融合出来的），或者要不要麦克风权限；数据源页看这个数据源。判定「默认算敏感」：只有光线、气压、距离、温湿度这些明确不受影响的传感器类型和非传感器数据源（卫星、无线、电池）不算。录制按钮从导航图给页面的路由认出所在页面（`HapticPages`），认不出也算敏感。单元测试锁住了推导出来的敏感工具。
- 敏感页面**录制期间**（正在开始、录制中、正在保存）整个界面不出任何触感；开始的那一下也不出（否则记录的头几十毫秒里就是我们自己的振动）；停止的那一下等录制器真的停了、文件收尾了（「已保存」）才出。这些由 `RecordButton` 自己处理，接录制的页面不用管。
- 没在录制时：用户自己点出来的触感照常出；读数自动触发的「到位」只在专门设计过的工具里出（上表）。
- 页面要在别的时候安静（例如以后某个工具在测量一个声音事件），用 `QuietHaptics(active, reason)`：登记着的时候整个界面的触感都被压掉，离开组合自动解除。

### 「到位」的回差和间隔

读数驱动的触感一律用 `ArrivalDetector`（纯函数，有单元测试）配 `ArrivalHaptic(…)`：

- **回差**：进入的判定比离开的判定窄。水平仪进入用和反色同一个判定（显示 0.4° 以内），离开要到 1.0°；指南针进入是读数显示 0°，离开要偏开 5°；量角器进入是显示整 90.0°，离开要拖开 1°。报过一次以后要先离开再回来才会再报，在两个阈值之间抖动不会连发。
- **一开始不上膛**：打开页面时读数已经在目标上（手机平放着打开水平仪）不振。
- **屏蔽期**：报出后 0.4 秒里的读数不能让它重新上膛。触感本身会让加速度计、磁力计抖一下，这一下不算离开，不会「离开 → 再进入 → 再振」地循环。
- **最小间隔**：读数驱动的两次至少隔 1.5 秒，手拖动的（量角器）0.3 秒。间隔没到时回到目标上，这一次直接作废，不会等间隔到了再补一下。
- 拖得快、转得快时一帧可能跳过很窄的进入区间：给 `crossWindow`，偏差在窗口里换了正负号也算到位。

### 调试

debug 包每次请求打一行日志：`adb logcat -s ToolboxHaptics`，内容是 `kind=… origin=… result=PERFORMED / QUIET / THROTTLED`（被安静压掉的写 `by=recording`），以及 `quiet on / off`。模拟器没有马达，靠这些日志验证。

### 加新工具时

- 用共用组件（`OptionGroup`、`StepperRow`、`RecordingActionRow`……）就自动有触感和安静规则，不用另写。
- 后台做完才知道成败的事（保存文件、写标签、连接设备）用 `TransitionHaptic(value, origin) { from, to -> … }`：状态变了才问一次规则，进入页面时已有的状态不振。规则写成页面模型里的纯函数并加测试（例子：`linkHaptic`、`NfcUiState.outcomeHaptic`）。系统自己会振的时刻（NFC 贴上标签的那一下）不要再叠一次。
- 自己的开关用 `ToggleHaptic`；「到位」先想清楚是不是真的有意义，再用 `ArrivalDetector`，不要每过一个刻度就振。
- 本身就用振动马达做功能的工具（节拍器的振动）不要再加触感。

## 组件

一行一个，参数详见代码里的 KDoc。

| 组件 | 说明 |
| --- | --- |
| `Modifier.pressable(enabled, role, onClickLabel, interactionSource, onClick)` | 可点击 + 按下缩放 0.94 并回弹。放在修饰符链前面（背景、裁剪之前），整块一起缩 |
| `Modifier.pressScale(interactionSource)` | 只加缩放反馈，点击由别处处理 |
| `PressScaleIndication` | 主题已把它设为默认 `LocalIndication`，普通 `clickable` 也是缩放反馈，没有水波纹 |
| `CircleIconButton(icon, onClick, contentDescription, …, containerColor, contentColor, enabled, size = 48.dp)` | 圆形图标按钮；`size` < 48 时点击区仍补到 48 |
| `BackButton` / `InfoButton` / `SearchButton(onClick, contentDescription)` | 顶栏的三种按钮 |
| `ToolboxIcons.*` / `CategoryIcons.*` / `SourceIcons.*` | 矢量图标，见下面「图标」 |
| `SegmentedToggle(labels, selectedIndex, onSelect, modifier, disabledIndices)` | 页签式切换（白底槽里一个深色块）：工具 / 数据源、磁北 / 真北。读屏是 Tab。选参数值用下面的 `OptionGroup`。选中块会滑、能拖，见「动效」一节的「选中块」 |
| `NumericText(text, modifier, style, color, textAlign, minFontSize, autoShrink)` | 单行读数，放不下自动缩小。只按宽度缩小：量文字时不受父布局的高度上限影响，放进固定高度的格子里也不会越缩越小。选出的字号和 Compose 的 `TextAutoSize.StepBased`（1 sp 一档）完全一样，但放得下时每次文字变化只试排一次，不再二分试排七八次 |
| `HeroReading(value, unit, modifier, style = readingHero, color, unitStyle)` | 大读数 + 单位，基线对齐、间距 8。角度的「°」「′」「″」紧贴数字，和数字同一个字号（「12.3°」）；「°C」「m/s²」「lux」照常留间距 |
| `ReadingCard(label, value, modifier, dark, size, numeric, caption, onClick, onClickLabel)` | 读数卡，白 / 深两种；可点时 `onClickLabel` 给读屏念「点了做什么」；`size` 是 `ReadingCardSize.Compact/Small/Medium/Large`（18/24/28/30），Compact 用于色彩侦测的 RGB / HSL 三格。标签和说明行高固定 1.5 倍、字形按比例放置，拉丁字母（「RGB」「lux」）和中文（「亮度」「倾角」）并排时基线对齐 |
| `ReadingCardRow(modifier, spacing) { … }` | 一排等宽等高的卡片（读数卡、分类色块都可以）。高度按每格实际测量的最高值，不靠固有高度，所以格子里有 `FlowRow`、会换行的文字也不会被裁。水平仪、测光表、指南针以前用的绕路件 `EqualHeightCardRow` 已删除 |
| `StatusChip(text, modifier, tone)` | 状态标签：`ChipTone.Ink`（深）、`Alert`（红）、`Track`（浅灰小号） |
| `StatusChip(text, containerColor, contentColor, modifier)` | 自定颜色，颜色变化有过渡（水平仪反色） |
| `InstrumentPanel(containerColor, modifier, contentPadding, verticalArrangement) { … }` | 分类色主读数区，圆角 36 |
| `InstrumentStage(containerColor, modifier) { … }` | 正方形仪表区，圆角 44，内容居中叠放并裁切 |
| `PrimaryActionButton(text, onClick, modifier, active, activeContainerColor, activeContentColor, recordDot, enabled, textKey = active)` | 60 dp 主按钮；`active` 时圆角 30 → 20 并换色，录制圆点变方块和圆角用同一个 `morph()` 弹簧，形状和底色在绘制阶段读，变形时不重组。`textKey` 变了（默认跟着 `active`）时文字淡出淡入（`contentSwap()`）；同一种类里文字原地更新，所以「停止 01:23」这种每秒变的文字不会一直闪，自己传 `textKey` 时也只按种类取。放在 `ToolScaffold` 的 `bottomBar` 里时四周带一圈淡阴影（`floatingHalo`，ink 色，跟着变形中的圆角走），放在页面内容里时没有 |
| `SecondaryActionButton(text, onClick, modifier, enabled)` | 60 dp 白色次要按钮；可用 / 不可用的颜色用 `controlColor()` 过渡；阴影规则同主按钮 |
| `ToolActionRow(primary, modifier, secondary)` | 工具页底部的主 + 次按钮行。次要按钮的文字变长变短、出现或消失时它占的宽度用 `layoutChange()` 弹簧过渡：主按钮平滑变宽变窄，次要按钮按新宽度排好、从右边滑到位（不逐帧重新折行）。要有这个过渡，页面在两种情况下要调同一个 `ToolActionRow`，`secondary` 传 null 或 lambda，不要用 `if` 分成两处调用 |
| `RecordingActionRow(state, onToggle, onOpenRecord, onDismiss, modifier, enabled, secondary)` / `RecordingStatus(state, onOpenRecord, onDismiss, modifier, gap)` | 带录制的操作行，见 `docs/recording.md`。状态条出现时展开（`expandEnter()`）、消失时收起（`collapseExit()`），录制中 → 已保存 / 出错原地换内容（`contentSwap()`，按状态的种类，计时、行数的更新不算） |
| `ToolTopBar(title, onBack, backContentDescription, modifier, onInfo, infoContentDescription, titleStyle, titleColor)` | 返回 / 标题 / 说明卡按钮。标题最多两行；厂商传感器那种没有空格的长名字在「.」「_」「/」后面断行，两行还放不下时去掉中间一段换成「…」，读屏念完整标题 |
| `ToolScaffold(title, onBack, backContentDescription, modifier, onInfo, infoContentDescription, bottomBar, overlay, sectionGap, titleStyle, titleColor, edgeBlur) { … }` | 工具页骨架：顶栏固定，`overlay` 放浮层；模糊时（Android 12 起）顶栏浮在滚动区上面，滚动区从状态栏下沿开始，内容滚上去时从返回按钮和标题后面滚过，越往上越模糊、越淡（`scrollEdgeFade`，模糊带是顶栏那一截再往下 12 dp），顶栏那一截不往下传点击和拖动，读屏先念顶栏；顶栏、内容、操作行按这个顺序摆放（键盘 Tab 的焦点顺序跟着它），顶栏和操作行用 zIndex 画在内容上面；状态栏后面始终是底色，静止时内容离顶栏 `sectionGap`，和以前一样（Android 11 及以下、`edgeBlur = false` 时照原来排：滚动区从顶栏下沿开始，顶栏后面不透出内容，顶栏下面 24 dp 淡出，下拉光晕、回弹拉伸、读屏范围都在顶栏下面。滚动内容里有 SurfaceView 的页面传 `edgeBlur = false`，目前是 AR 测量）；`sectionGap` 默认 14，v2 页面传 `SectionGapCompact`。左右 20 留白（加 safe drawing 的左右边）只是内容的内边距，滚动区本身贴着屏幕左右边和底边，不在留白处裁切。`bottomBar`（操作行）浮在滚动内容上方：内容可以从按钮两边、中间和下面滚过，一直到屏幕底边（手势条后面）；静止时内容底部留「操作行实测高度 + `sectionGap` + 手势条」，滚到底和以前一样落在按钮上方。没有底部操作行时内容底部留手势条 + 20。操作行变高变矮（录制状态条展开）时这段留白用 `layoutChange()` 弹簧平滑过渡（只重新排版、不重组）；`bottomBar` 从 null 变成有时操作行升起来（`sheetEnter()`），变回 null 时落下去，留白同样过渡。焦点控件（输入框）滚进视野时按「顶栏和顶边过渡带下面、操作行上方」算，不会停在顶栏后面、过渡带里或按钮后面；软键盘弹出时操作行和滚动区一起让到键盘上方。分类页也用它（`titleStyle = sectionLabel`、`titleColor = inkSecondary`） |
| `InfoSheet(visible, onDismiss, accentColor, title, closeContentDescription, rows, modifier)` | 说明卡；`rows` 是 `InfoSheetRow(label, text)` 列表，小标题由页面传：测量类用 `ui_info_measures / range / error / failure`（能测什么 / 范围 / 误差 / 何时失灵），发出类（闪光、色光、频闪）用 `ui_info_does / range / caution / failure`（能做什么 / 范围 / 注意 / 何时失灵），行数不限。项目名一栏按最长的项目名定宽，不折行；窄屏大字下这一栏要超过三成宽度时，改成项目名在上、内容在下。内容长到要在卡片里滚动时，滚上去的部分在卡片上沿淡进 inkFill 底 |
| `Modifier.scrollEdgeFade(state, color, barPx, blur)` | 滚动区顶边的过渡（渐进模糊 + 底色），`state` 是 `ScrollState` 或 `LazyListState`，`color` 是滚动区后面的底色，`barPx` 是浮在上沿的顶栏高度（没有时不传；不模糊时顶栏不该浮在滚动区上面，也不传），`blur = false` 只淡出。见下面「滚动区顶边」 |
| `SectionLabel(text, modifier, live)` | 13 sp 小节标签，`live` 时前面有闪烁红点 |
| `SectionTitle(text, modifier, tag)` | 15 sp 分栏标题 + 浅灰小标签，标签太长时换到下一行 |
| `LiveDot(modifier, color)` | 闪烁的实时红点 |
| `CategoryTile(title, subtitle, color, icon, onClick, modifier, wide)` | v2 首页分类色块：最低 100 dp，右下 36 dp 静态图标，`wide` 横跨两列（68 dp，图标 28） |
| `CategoryBanner(title, subtitle, color, icon, modifier)` | v2 分类页头部：分类色、圆角 36、大标题 + 52 dp 图标 |
| `PermissionPrompt(state, rationale, onAction, modifier, containerColor)`（`core/permission`） | 权限提示，占主读数区的位置；`containerColor` 传所属分类色，和主读数区一致 |

v0.0.1 首页的循环小图形色块（`CategoryTile { glyph }` 和七个 `*Glyph`）在 v0.0.2 删掉了，v2 只用静态的 `CategoryIcons`。

### 滚动区顶边

固定的顶栏（或状态栏）和滚动内容相接的地方，不用一条直线把内容切掉，而是用 `Modifier.scrollEdgeFade(state, color, barPx, blur)`
让内容一点一点模糊、淡进底色，依稀可见，到边缘处完全看不见：

- **模糊带**：上面浮着顶栏时（`barPx`，工具页）是顶栏那一截（状态栏下面的 20 留白 + 按钮和标题那一行，默认 68 dp，大字体、两行标题时跟着变高）
  再往下伸出 12 dp（`ScrollEdge.BarOverhang`），默认共 80 dp：内容从返回按钮和标题后面滚过，到标题下面才完全清楚。
  没有顶栏时（首页、搜索页、说明卡）高 24 dp。带子下沿清晰，往上模糊半径按 smoothstep 变大，
  最上沿是带高的 18%（80 dp 的带子约 14 dp，24 dp 的约 4 dp，半径按 σ = 半径 / 2 算）。
- **底色**：模糊带上面再盖一层同色渐变，上沿完全是底色（看不出滚动区的边）。
  - 有顶栏时：顶栏那一截从 1 降到 0.4（`ScrollEdge.TITLE_VEIL`），下面伸出的 12 dp 再从 0.4 降到 0，两段都按 smoothstep，在顶栏下沿接平。
    默认顶栏中间 0.7、标题中线附近约 0.57、标题字的下沿约 0.46：模糊过的内容在标题后面依稀可见；
    标题的字总在顶栏里，深色块（`inkFill`、取景框底色）滚到标题后面时标题（ink）还有 4.2:1 / 3.5:1，高于大字号要求的 3:1，大字体、两行标题时也一样。
    渐变的色标有一个正好落在顶栏下沿，画出来的底色在顶栏里不会低于 0.4。
  - 没有顶栏时：带子中间约 0.75，靠近下沿很快到 0。
  按钮、标题画在最上面，不被模糊。
- **静止在顶部时不画**，页面和没有过渡时完全一样。往上滚的头 12 dp 里从无到有（底色浓度线性加到满，模糊半径分 4 档跟着变大；跟着滚动距离，
  不是按时间的动画，减少动态效果时也一样），滚回顶部又消失。12 dp 不超过工具页内容离顶栏的距离（`sectionGap` 12 / 14），内容滚到顶栏下沿时它已经是满的。
- **只模糊这一条**：内容录进一层（一份绘制记录，不是离屏缓冲），带子下面照常画这一层（裁掉带子那一截），带子里再把它画进一层只有带子大小的图层，在图层上按位置模糊，不模糊整页。
  - Android 13 起：Compose 的渐进模糊（`BlurRadiusSpec.verticalGradient`），每一行的半径连续变化，9 个点之间线性插值。
    它是两遍（横、竖）全分辨率的着色器，每个像素沿一个方向取约「半径（像素）」个点，没有降采样：带子越高、半径越大越费 GPU。
  - Android 12：系统模糊没有逐行变的半径，叠两张不同半径的模糊和清晰的原图，各乘一条竖向渐变遮罩再加起来（相邻两张交叉淡入淡出）。中间位置会有一点重影，比只叠一张接近逐行变化。
  - Android 10 / 11：原来的淡出——顶边盖一条 24 dp 的底色到透明的渐变（smoothstep），每帧只多画一个矩形。
    工具页这时不让顶栏浮起来，滚动区照原来从顶栏下沿开始：只在绘制时把顶栏那一截裁掉的话，下拉到顶的光晕（最高约屏宽的 16%）会整段藏在顶栏后面，
    读屏也还能停在看不见的内容上。修饰符本身收到 `barPx` 又不模糊时，仍会把顶栏那一截裁掉、在它下面淡出，只作兜底。
  - 模糊效果按带子尺寸和档位缓存，带子尺寸变了才重建；滚动时不新建对象。滚动位置、顶栏高度只在绘制阶段读，滚动时不重组。
- 相机预览（TextureView）、图表都能模糊。SurfaceView（GL 画面）在窗口下面单独合成，画不进图层，模糊不到：滚动内容里有它时传 `blur = false`（`ToolScaffold(edgeBlur = false)`），照原来淡出。
- `color` 必须等于滚动区后面的底色，不然看得出一条色带。
- 已经用上的：`ToolScaffold`（全部工具页、数据源详情页、分类页）、首页列表（状态栏下面那条线）、搜索页的结果列表、`InfoSheet` 和几张输入 / 确认卡的内部滚动。
  新写「固定头部 + 滚动内容」时也加上：放在 `verticalScroll` 外面（或 `LazyColumn` 的 modifier 上）、避让系统栏的内边距之后，过渡从这个修饰符的上边缘画起。
- 底部浮动的操作行、首页浮动导航栏后面没有过渡：内容照常从按钮旁边、下面滚过去。

### v2 新增组件

都在 `ui/components`，组件展示页「v2 设计稿」一节和两个示例页（「v2 工具页」「v2 首页」）里有活数据的样子。参数都是普通数据和 lambda；高频读数一律传 `() -> String` 或 `TimeSeriesBuffer`，在小范围重组或绘制阶段读。

| 组件 | 说明 | 设计稿 |
| --- | --- | --- |
| `BottomNavBar(items: List<BottomNavItem>, selectedIndex, onSelect, modifier)` | 底部导航栏：白色药丸浮在内容上（四周一圈淡阴影，`floatingHalo`），外边距 20，选中项深色（深色胶囊滑过去，不能拖）。自己避让手势条；页面内容底部留 `BottomNavClearance`。读屏是 Tab，大字体下文字换到图标下面 | HomeA / DataList / Records 底部 |
| `TimeSeriesBuffer(capacity, lineCount = 1..16)` | 定长环形缓冲：`add(t, v…)`、`clear()`、`replaceAll(…)`、`TimeSeriesBuffer.of(spanMillis, lines…)`。写入只改 `version`，图表在绘制阶段读它重画，不触发重组。常见的是三轴加合成值 4 条；厂商私有的原始数组按分量挑线时最多 16 条 | — |
| `rememberHistoryBuffer(history: Flow<HistorySnapshot>, lineCount = 4, withMagnitude = true, capacity, minActiveState = STARTED)` / `TimeSeriesBuffer.setFrom(snapshot, withMagnitude)`（`ui/HistoryCharts.kt`） | 把数据源的 `historySnapshots(…)` 快照流接到图表上：每份快照整段替换缓冲（`replaceAll`），只重画图表、不重组页面。只在页面至少 `STARTED` 时收集（`repeatOnLifecycle`），退到后台不再读快照。线序是各分量、最后合成值：三轴数据源对上 `ChartLines.threeAxisWithMagnitude`；单分量传 `lineCount = 1, withMagnitude = false`；分量不止三个时 `withMagnitude = false`，有几条线填几个分量 | — |
| `rememberHistoryBuffer(history, axes: List<Int>, withMagnitude = false, …)` / `TimeSeriesBuffer.setFrom(snapshot, axes, withMagnitude)` | 按下标挑分量：第 k 条线是第 `axes[k]` 个分量，`withMagnitude` 时最后加一条前三个分量的合成值；下标超出范围的线是空的。四元数传 `axes = listOf(0, 1, 2, 3)`，厂商数组的某个通道传 `listOf(channel)` | — |
| `TimeSeriesChart(data, lines, contentDescription, modifier, windowMillis = 10_000, range, referenceLines, yLabels, emptyText, height = 110.dp)` | 最近一段时间的曲线：`ChartRange.Fixed(min, max)` 或 `Auto(minSpan, includeZero, padding)`；每像素取最小 / 最大值抽稀；NaN 断线；没数据时显示 `emptyText`。`Auto` 的纵轴：数据超出就立即放大；需要的范围明显变小（空出四分之一以上）时在一两秒里慢慢收回，不跟着窗口里的最大最小值每帧抖；刻度数字和曲线按同一个范围画，任何时候都对得上；「减少动态效果」时直接收到位。画笔按尺寸缓存，刻度数字只在纵轴范围变了时重新量 | DataAccel / DataLight 等「最近 10 秒」 |
| `ChartLine(color, width, dotted)` / `ChartLines.primary / x / y / z / comparison / threeAxisWithMagnitude` | 曲线样式：合成值 ink 粗线，X / Y / Z 用 `series*` 细实线；`comparison` 是 inkSecondary 点线，给和主线对照的另一种算法（双频的伪距） | 同上 |
| `ChartCard(title, modifier, legend) { chart }` / `ChartLegend(text, modifier, line)` | 白卡片包住曲线，下面一行图例 | 同上 |
| `Sparkline(data: TimeSeriesBuffer, modifier, line, maxPoints = 16, color)` / `Sparkline(values: List<Float>, …)` | 64 × 24 的迷你曲线，只画图形，读屏忽略 | DataList 每行右边 |
| `DataSourceRow(name, value: () -> String, unit, dotColor, onClick, modifier, icon, sparkline)` | 数据源列表行：色点（或 `icon`）+ 名称 + 迷你曲线 + 读数和单位，圆角 18。名称优先：放了曲线名称就放不下一行时（窄屏大字）这一行不画曲线，页面不用自己判断屏宽。读数一栏宽度只增不减，数字位数变了名称不跳 | DataList |
| `DataSourceRow(name, statusLabel, dotColor, modifier, icon)` | 不可点的数据源行（这一轮不接的）：浅灰底、右边白底状态标签（「待做」），没有读数和曲线。稿里没画，按工具卡「待做」的样子补的 | DataList |
| `RecordRow(title, subtitle, duration, color, onClick, modifier)` | 记录列表行 | Records |
| `RecordsHeader(summary, modifier, action, onAction, actionEnabled)` | 记录页顶部：条数 / 占用 + 「全部导出」小按钮 | Records |
| `EmptyState(title, message, modifier, icon, action, onAction)` | 空列表。稿里没画，按白卡片 + 图标 + 说明补的 | — |
| `ToolTile(name, blurb, onClick, modifier, status, statusLabel, requirement, liveValue, accentColor, wide)` | v2 分类页工具卡：普通白卡；有 `liveValue` 时深色卡 +「318 lx · 实时」；`ToolTileStatus.Todo / Unsupported` 浅灰底 + 白底状态标签、不可点（稿里没画，不用半透明）。`wide` 是横跨整行的横排版式（稿里没画，照首页「设备本体」宽色块补的）：最低 58 dp，左边名称，后面跟硬件要求标签和说明（放不下时换到名称下面），状态标签或「· 实时」那一行靠右 | Cat*.dc.html `.c` |
| `TileGrid(itemCount, modifier, columns = 2, spacing = TileGap, widenLast = false) { index -> … }` | 两列等高网格，放工具卡。`widenLast = true` 时张数是单数的那一栏，最后一张独占一行、横跨整行，`item` 里用 `isWide`（`TileGridScope`）传给 `ToolTile(wide = …)`；分类页每一栏都这么用。数据源详情页的键值小格不放宽 | Cat* |
| `Tag(text, modifier, compact)` | 浅灰小标签（「需 ARCore」「不需要权限」） | Cat* / DataDetail |
| `SourcePill(text, onClick, modifier, dotColor, enabled = true, disabledReason)` / `ToolPill(text, containerColor, onClick, modifier, statusLabel)` / `SmallPillButton(text, onClick, modifier, enabled, containerColor)` | 药丸：数据源（白底 + 色点）、工具（分类色）、小按钮。看起来 40 高，点击区补到 48。`SourcePill(enabled = false)`：浅灰底、次要文字色、灰圆点、不可点，读屏在名称后念 `disabledReason`（「本机没有」「待做」）。`ToolPill(statusLabel = …)`：浅灰底、名称后面跟白底状态标签（「待做」「本机不支持」）、不可点。这两种状态稿里没画，按工具卡「待做」的样子补的 | Cat*「背后的数据源」、DataDetail「用到它的工具」 |
| `PillRow(modifier, label) { pills }` | 一行会换行的药丸，可带小标题 | 同上 |
| `ControlCard(modifier, title, trailing) { … }` | 白色控件卡，圆角 22 | Exposure / Strobe / ColorGen |
| `StepperRow(value, caption, onDecrement, onIncrement, modifier, canDecrement, canIncrement, valueStyle, valueColor, captionColor, …ContentDescription)` | − 值 + 步进器，56 dp 圆按钮。长按连续：400 ms 后开始，每步间隔 ×0.85 直到 30 ms。值有 `liveRegion`，读屏能听到变化 | Exposure 光圈、Strobe Hz、ColorGen 亮度 |
| `OptionGroup(labels, selectedIndex, onSelect, modifier, disabledIndices)` | 选参数值的一排药丸（读屏是单选）。和 `SegmentedToggle` 的区别：这个选「值」，那个切「页签」。选中块和它一样会滑、能拖，**拖到别的格松手时才回调 `onSelect`** | Exposure ISO、Strobe 光源 |
| `SwatchPicker(colors, selectedIndex, onSelect, contentDescriptions, modifier, columns = 6)` | 色块选择器：44 dp 色块，内侧 2 dp 浅灰边（白色块要看得见），选中外圈 3 dp ink | ColorGen 预设 |
| `NoteBar(text, modifier, label, tone, content)` | 说明条：小标题（`ui_note_reference / caution / usage / formula / limit`）+ 正文；`NoteTone.Caution` 是深色底白字；有 `content` 时圆角 28，下面放 `ReferenceScale` | 各页底部「参照」「注意」 |
| `ReferenceScale(position: () -> Float?, modifier, band, marks: List<ScaleMark>)` | 0–1 的参照刻度条：正常范围带 + 当前位置圆点 + 刻度字 | DataAccel / DataLight「参照」 |
| `KeyValueGrid(items: List<KeyValue>, modifier, columns = 3)` | 键值格（型号、量程、采样率…），每格文字可换行，大字体下格子长高。`KeyValue(label, value, wide = true)` 的格子独占一整行，给型号、厂商这种长值，值在「.」「_」「/」后面断行、不从单词中间折断；宽格子放在前面，后面的普通格子照常按 `columns` 排 | DataDetail「这个传感器」 |
| `DataReadingPanel(label, value: () -> String, unit, modifier) { trailing }` | 数据源详情页的白色读数区，圆角 32，`readingLarge` + `unitMedium`（用 `HeroReading`，角度单位紧贴数字） | DataAccel / DataLight 顶部 |
| `AxisValues(labels, lines, values: () -> List<String>, modifier)` | 每个分量一行：一小段对应颜色的线 + 轴名 + 右对齐的值。各行的值一栏一样宽：至少 56 dp，放得下出现过的最长的值（按当前字号量，大字体也放得下），只增不减。量过的字符串记下宽度，读数来回跳时不再重量 | DataAccel |
| `CameraViewfinder(modifier, height = 250.dp, label, overlay, contentDescription) { preview }` | 相机取景框外壳：深灰占位 + 「相机画面」字；`ViewfinderOverlay.Crosshair` / `SampleRing { color }` / `None`。真的预览放进 content | ColorPick / Flicker |

### 图标

都是代码画的 `ImageVector`，`Icon(…, tint = …)` 着色，不依赖图标库。

- `ToolboxIcons`（24 视口，22 dp 显示）：`Back` `Search` `Info` `Close` `Plus` `Minus` `NavTools` `NavSources` `NavRecords` `Export`。v2 稿的「i」是文字，这里用图标。
- `CategoryIcons`（36 视口，线宽 3.6）：七个分类的静态图标，`Category.icon` 直接取。v2 首页色块和分类页头部用。
- `SourceIcons`（24 视口，线宽 2.2）：每个数据源一个，`DataSourceId.icon` 取，认不出的回落到 `Sensor`。**稿里没有**，数据源列表只有色点，这套是按同样的线条风格补画的，用不用由页面决定。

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
