package dev.toolbox.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.pageBar
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

/**
 * 工具页顶栏：左边返回，中间标题，右边说明卡按钮「i」。
 * 没有说明卡（[onInfo] 为 null）时右边留出同样宽的空位，标题保持居中。
 *
 * 标题太长（大字体、厂商传感器的英文名）时换行，最多两行，各行长度平均。
 * `xiaomi.sensor.aod.ambient_light…` 这种没有空格的名字在「.」「_」「/」后面断行，不在单词中间断开；
 * 两行还放不下时去掉中间一段、换成「…」，开头和结尾留着（见 [TitleFit]）。读屏念完整的标题。
 *
 * @param titleStyle 默认 20 sp 粗体；分类页的面包屑「工具 / 声音」用 sectionLabel 配次要文字色。
 * @param action 右上角换成别的圆形图标按钮（记录详情的删除），代替说明卡按钮。
 */
@Composable
fun ToolTopBar(
    title: String,
    onBack: () -> Unit,
    backContentDescription: String,
    modifier: Modifier = Modifier,
    onInfo: (() -> Unit)? = null,
    infoContentDescription: String? = null,
    titleStyle: TextStyle = ToolboxTheme.typography.pageTitle,
    titleColor: Color = ToolboxTheme.colors.ink,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackButton(onClick = onBack, contentDescription = backContentDescription)
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val style = titleStyle.headingLineBreak().copy(textAlign = TextAlign.Center)
            val measurer = rememberTextMeasurer()
            val width = constraints.maxWidth
            val shown = remember(title, style, width, measurer) {
                TitleFit.fit(title) { candidate ->
                    !measurer.measure(
                        text = candidate,
                        style = style,
                        maxLines = TitleFit.MAX_LINES,
                        constraints = Constraints(maxWidth = width),
                    ).hasVisualOverflow
                }
            }
            Text(
                text = shown,
                style = style,
                color = titleColor,
                maxLines = TitleFit.MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        heading()
                        // 显示的是加了断行点或去掉中间一段的标题：读屏念原来的完整标题
                        if (shown != title) contentDescription = title
                    },
            )
        }
        if (action != null) {
            action()
        } else if (onInfo != null) {
            InfoButton(onClick = onInfo, contentDescription = infoContentDescription.orEmpty())
        } else {
            Spacer(Modifier.size(ToolboxDimens.MinTouchTarget))
        }
    }
}

/**
 * [ToolTopBar] 标题的排法。纯函数，单元测试覆盖。
 *
 * 厂商传感器的名字常是 `xiaomi.sensor.aod.ambient_light_and_proximity_fusion` 这种一长串，中间没有空格，
 * 系统只能在单词中间硬断。这里在「.」「_」「/」后面（后面跟着字母时）插入零宽空格，给断行一个合适的位置；
 * 两行还放不下时，从中间去掉若干字符换成「…」，开头（厂商、类别）和结尾（Wakeup / Non-wakeup）都留着。
 */
internal object TitleFit {
    const val MAX_LINES = 2
    const val ELLIPSIS = "\u2026"
    private const val ZERO_WIDTH_SPACE = '\u200B'

    /** 在「.」「_」「/」后面、字母前面加一个零宽空格。中文标题、带空格的标题不受影响。 */
    fun breakable(text: String): String = buildString(text.length + 8) {
        text.forEachIndexed { i, ch ->
            append(ch)
            val next = text.getOrNull(i + 1)
            if ((ch == '.' || ch == '_' || ch == '/') && next != null && next.isLetter()) append(ZERO_WIDTH_SPACE)
        }
    }

    /**
     * 放得下就是 [breakable] 后的整个标题；放不下时保留尽量多的字符，去掉的在中间。
     *
     * @param fits 这段文字在标题区里是否放得下（最多 [MAX_LINES] 行、不超宽）。
     */
    fun fit(title: String, fits: (String) -> Boolean): String {
        val full = breakable(title)
        if (fits(full)) return full
        var lo = 0
        var hi = title.length - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (fits(middle(title, mid))) lo = mid else hi = mid - 1
        }
        return middle(title, lo)
    }

    /** 保留 [keep] 个字符：前面一半，后面一半，中间是「…」。不把一个字（代理对）拆成两半。 */
    fun middle(title: String, keep: Int): String {
        var head = keep - keep / 2
        var tailStart = title.length - keep / 2
        if (head in 1 until title.length && title[head - 1].isHighSurrogate()) head--
        if (tailStart in 1 until title.length && title[tailStart].isLowSurrogate()) tailStart++
        return breakable(title.substring(0, head).trimEnd()) + ELLIPSIS + breakable(title.substring(tailStart).trimStart())
    }
}

/**
 * 工具页骨架（PRD「页面结构 · 工具页」）：
 *
 * - 整页浅灰底，顶栏和内容避开状态栏、导航栏、刘海（safe drawing），四周留白 20。
 * - 顶栏 [ToolTopBar]，固定不动。模糊时（Android 12 起、[edgeBlur] 为 true）**浮在滚动区上面**：滚动区从状态栏下沿开始，
 *   内容静止时从顶栏下面 [sectionGap] 处开始，往上滚时从返回按钮和标题后面滚过，越往上越模糊、越淡
 *   （[scrollEdgeFade]，模糊带是顶栏那一截再往下 12 dp），到状态栏下沿完全看不见，不是在一条直线上被切掉。
 *   状态栏后面始终是页面底色。静止在顶部时没有过渡，排版和以前完全一样。
 *   顶栏那一截不往下传点击和拖动（点不到后面的内容），读屏先念顶栏，键盘 Tab 也先到顶栏。
 *   不模糊时（Android 11 及以下、[edgeBlur] 为 false）照原来：滚动区从顶栏下沿开始，顶栏后面不透出内容，内容在顶栏下面 24 dp 里淡进底色；
 *   下拉到顶的光晕、回弹拉伸从顶栏下沿起，滚到顶栏那一截的内容也不在读屏范围里。
 * - 中间是内容列，块与块之间 14，内容超出时可以滚动（窄屏、大字体）。滚动区域左右和下面都铺到屏幕边上：
 *   左右的 20 留白是内容自己的内边距（块的边缘不会在留白处被切掉），下面一直滚到手势条后面。
 * - 底部一行操作 [bottomBar]，通常是 [ToolActionRow]：**浮在内容上方**，离屏幕左右和底边（手势条之上）各 20，
 *   不随内容滚动。只有按钮本身挡住内容，按钮旁边、中间、下面都能看到滚过去的内容，没有整条底色带。
 *   按钮带一层很淡的阴影（见 [PrimaryActionButton]），浮在白卡片上也分得出来。
 *   内容列底部按操作行的实际高度留白（再加 [sectionGap]），不滚动时排版和操作行不浮动时一样，
 *   滚到底时最后一块停在按钮上方；获得焦点的输入框也只会被滚到按钮上方，不会停在按钮后面。
 *   操作行变高变矮（录制状态条展开、收起）时这段留白跟着平滑变化；[bottomBar] 从 null 变成有（数据源页收到第一条读数）
 *   时操作行从下面升起来，变回 null 时落下去，留白同样平滑过渡。
 *   键盘弹出时操作行停在键盘上方。
 * - [overlay] 画在最上层、铺满整屏（不受留白和系统栏约束），用来放 [InfoSheet] 这类浮层。
 * - [sectionGap]：块间距。v0.0.1 的五个工具页是 14；v2 稿的新工具页、分类页、数据源页是 12，
 *   传 [ToolboxDimens.SectionGapCompact]。
 * - [titleStyle] / [titleColor]：顶栏标题的样式，分类页的面包屑「工具 / 声音」用 sectionLabel 配次要文字色。
 * - [edgeBlur]：滚动内容里有 SurfaceView（GL 画面）时传 false。它在窗口下面单独合成，模糊不到，滚到顶栏后面会被截成一条硬边；
 *   传 false 时照原来排：滚动区在顶栏下面，顶边淡出。相机预览（TextureView）不用传。
 * - [depth]：页面里换内容时现在在第几层，列表 0，点开一项的详情 1。每一层各有自己的滚动位置：
 *   进详情从最上面开始，回列表还在原来的地方。详情和列表共用一个滚动位置的话，滚下去再点开，短的详情会停在最底下。
 *   两层的内容各放在一个 [SwapPane] 里，过渡用 [dev.toolbox.ui.theme.ToolboxMotion.pageSwap]。
 * - [held]：按了「锁定」，读数停住了。里面的读数当时就写成停住的那个数，不再等换数字的节奏（[LocalReadingsHeld]）。
 *
 * 例：
 * ```
 * ToolScaffold(
 *     title = stringResource(R.string.tool_level),
 *     onBack = onBack, backContentDescription = …,
 *     onInfo = { showInfo = true }, infoContentDescription = …,
 *     bottomBar = { ToolActionRow(primary = { … }, secondary = { … }) },
 *     overlay = { InfoSheet(visible = showInfo, onDismiss = { showInfo = false }, …) },
 * ) {
 *     InstrumentStage(…) { … }
 *     ReadingCardRow { … }
 * }
 * ```
 */
@Composable
fun ToolScaffold(
    title: String,
    onBack: () -> Unit,
    backContentDescription: String,
    modifier: Modifier = Modifier,
    onInfo: (() -> Unit)? = null,
    infoContentDescription: String? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    overlay: @Composable BoxScope.() -> Unit = {},
    sectionGap: Dp = ToolboxDimens.SectionGap,
    titleStyle: TextStyle = ToolboxTheme.typography.pageTitle,
    titleColor: Color = ToolboxTheme.colors.ink,
    edgeBlur: Boolean = true,
    depth: Int = 0,
    held: Boolean = false,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val backdrop = remember { PanelBackdrop() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ToolboxTheme.colors.background),
    ) {
        ScrollingBody(
            sectionGap = sectionGap,
            bottomBar = bottomBar,
            edgeBlur = edgeBlur,
            depth = depth,
            held = held,
            topBar = {
                ToolTopBar(
                    title = title,
                    onBack = onBack,
                    backContentDescription = backContentDescription,
                    // 顶栏下面不留白：和内容之间的 sectionGap 放进滚动区（内容列的上内边距）。
                    // 模糊时顶栏浮在内容上面：这一截吃掉点击和拖动，不会点到后面模糊的内容；读屏先念顶栏再念内容
                    modifier = Modifier
                        .pointerInput(Unit) {}
                        .semantics {
                            isTraversalGroup = true
                            traversalIndex = -1f
                        }
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .padding(
                            start = ToolboxDimens.ScreenPadding,
                            top = ToolboxDimens.ScreenPadding,
                            end = ToolboxDimens.ScreenPadding,
                        ),
                    onInfo = onInfo,
                    infoContentDescription = infoContentDescription,
                    titleStyle = titleStyle,
                    titleColor = titleColor,
                    action = action,
                )
            },
            content = content,
            // 顶栏在状态栏下沿；模糊时滚动区也从这里开始，顶栏浮在它上面
            modifier = Modifier
                .recedes(backdrop)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        )
        CompositionLocalProvider(LocalPanelBackdrop provides backdrop) { overlay() }
    }
}

/**
 * 状态栏下面的部分：可滚动的内容列，加上顶栏和浮在内容上的底部操作行。
 *
 * 模糊时（[scrollEdgeBlurs]）滚动区从状态栏下沿开始，顶栏浮在它的上沿；内容列上面留「顶栏实测高度 + [sectionGap]」
 * （静止时内容的位置和顶栏不浮着时一样），上边缘的模糊带是顶栏那一截再往下一点。
 * 不模糊时照原来排：滚动区从顶栏下沿开始，内容列上面只留 [sectionGap]，上边缘是 24 dp 的淡出。
 * 过渡用 [scrollEdgeFade]，滚动位置只在绘制阶段读。
 * 先量顶栏和操作行，把它们的高度（操作行连同离底边的留白、手势条）记进 [FloatingBarSpace]，再量内容列；
 * 内容列在测量阶段读这些高度当上下留白，所以第一帧就是对的，顶栏、操作行高度变了（大字体下换行）也只重新排版、不重组。
 * 键盘弹出时整块在键盘上方（[WindowInsets.ime]），获得焦点的输入框按可见区域滚动。
 */
@Composable
private fun ScrollingBody(
    sectionGap: Dp,
    bottomBar: (@Composable () -> Unit)?,
    edgeBlur: Boolean,
    depth: Int,
    held: Boolean,
    topBar: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val space = remember { FloatingBarSpace() }
    val motion = ToolboxTheme.motion
    // 操作行从没有到有（数据源页收到第一条读数后）升起来，从有到没有时落下去；落下去的过程中还画着最后一次的内容
    val barVisibility = remember { MutableTransitionState(bottomBar != null) }
    barVisibility.targetState = bottomBar != null
    val lastBar = remember { arrayOf(bottomBar) }
    if (bottomBar != null) lastBar[0] = bottomBar
    // 内容列的底部留白：跟着操作行的高度平滑变化（状态条展开、操作行出现），不一下子跳
    val bottomPadding = rememberSmoothPx()
    // 有操作行时留白按操作行的高度算；操作行正在落下、留白还在收的时候也按这种算法排，收完再换回没有操作行的排法。
    // 有操作行时不读后面几个状态，平时不会因为它们重组
    val hasBar = bottomBar != null || barVisibility.currentState || !barVisibility.isIdle || bottomPadding.running
    val wantsBar = bottomBar != null
    val safeBottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
    val imeInsets = WindowInsets.ime
    val parentSpec = LocalBringIntoViewSpec.current
    val density = LocalDensity.current
    val fadePx = with(density) { ScrollEdge.FadeHeight.toPx() }
    val overhangPx = with(density) { ScrollEdge.BarOverhang.toPx() }
    // 模糊时顶栏浮在内容上面；不模糊时内容区照原来从顶栏下沿开始
    val blurs = scrollEdgeBlurs(edgeBlur)
    // 滚动把某一块带进视野时（获得焦点的输入框、键盘切换焦点），可见区域在顶栏和顶边过渡带下面、操作行上方
    val bringIntoView = remember(parentSpec, space, fadePx, overhangPx, blurs) {
        VisibleViewport(parentSpec, space, fadePx, overhangPx, blurs)
    }
    val scroll = rememberPageScroll(depth)
    val background = ToolboxTheme.colors.background
    val body: @Composable () -> Unit = {
        CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoView) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // 顶边：模糊时内容从顶栏后面滚过，越往上越模糊、越淡；不模糊时在顶栏下沿淡出。静止在顶部时不画
                    .scrollEdgeFade(scroll, background, barPx = if (blurs) space.topBar else null, blur = blurs)
                    .verticalScroll(scroll)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .then(if (blurs) Modifier.topSpace(space) else Modifier)
                    .padding(start = ToolboxDimens.ScreenPadding, top = sectionGap, end = ToolboxDimens.ScreenPadding)
                    .bottomSpace(bottomPadding, hasBar, safeBottom)
                    .contentRoom(space),
                verticalArrangement = Arrangement.spacedBy(sectionGap),
            ) {
                // 内容里面的滚动容器（横向列表之类）照常用外面的规则
                CompositionLocalProvider(
                    LocalBringIntoViewSpec provides parentSpec,
                    LocalBarSpace provides space,
                    LocalPageScroll provides scroll,
                    LocalReadingsHeld provides held,
                ) { content() }
            }
        }
    }
    val bar: @Composable () -> Unit = {
        AnimatedVisibility(
            visibleState = barVisibility,
            // 按钮顶边外面的阴影算进这一层的边界：升起、落下时淡入淡出，阴影不会被裁掉、停稳了才出现。
            // 左右和下面本来就有 20 的留白，不用再留。
            // 被它压着的卡片（GPS 的「卫星」）打开的页面收回来时，落到它下面，不会盖着它再突然退下去
            modifier = Modifier.pageBar().haloRoom(horizontal = 0.dp),
            enter = motion.barEnter(),
            exit = motion.barExit(),
            label = "bottom-bar",
        ) {
            val shown = bottomBar ?: lastBar[0]
            if (shown != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .insideHaloRoom(horizontal = 0.dp)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                        .padding(
                            start = ToolboxDimens.ScreenPadding,
                            end = ToolboxDimens.ScreenPadding,
                            bottom = ToolboxDimens.ScreenPadding,
                        ),
                ) {
                    CompositionLocalProvider(LocalFloatingActions provides true, content = shown)
                }
            }
        }
    }
    Layout(
        contents = listOf(body, bar, topBar),
        // 键盘弹出时，内容的可见区域和操作行都在键盘上方
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.ime.only(WindowInsetsSides.Bottom)),
    ) { (bodyMeasurables, barMeasurables, topMeasurables), constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = Constraints(maxWidth = width, maxHeight = height)
        val tops = topMeasurables.map { it.measure(loose) }
        val bars = barMeasurables.map { it.measure(loose) }
        val topPx = tops.maxOfOrNull { it.height } ?: 0
        // 在量内容之前写好：内容列的上下留白、顶边过渡带的高度在测量、绘制阶段读它们
        space.topBar.intValue = topPx
        space.barPx = bars.maxOfOrNull { it.height } ?: 0
        space.gapPx = sectionGap.roundToPx()
        // 留白要过渡到的值。没有操作行时和 bottomSpace 的另一种排法一样：手势条（键盘弹出时不算，见上面的 ime）+ 20
        val noBarPx = (safeBottom.getBottom(this) - imeInsets.getBottom(this)).coerceAtLeast(0) +
            ToolboxDimens.ScreenPadding.roundToPx()
        bottomPadding.setTarget(if (wantsBar) space.obscuredPx else noBarPx)
        // 模糊时内容区铺满、顶栏浮在上面。不模糊时内容区从顶栏下沿开始：下拉到顶的光晕、回弹拉伸从顶栏下沿起，
        // 滚到顶栏那一截的内容被滚动区裁掉，读屏也停不到（只在绘制时裁掉的话读屏还能停在上面）
        val bodyTop = if (blurs) 0 else topPx
        val bodies = bodyMeasurables.map { it.measure(Constraints.fixed(width, (height - bodyTop).coerceAtLeast(0))) }
        layout(width, height) {
            // 键盘 Tab 的焦点顺序按摆放的先后：顶栏、内容、操作行。
            // 顶栏和操作行靠 zIndex 画在内容上面、先接到点击，不靠后放
            tops.forEach { it.placeRelative(0, 0, zIndex = 1f) }
            bodies.forEach { it.placeRelative(0, bodyTop) }
            bars.forEach { it.placeRelative(0, height - it.height, zIndex = 1f) }
        }
    }
}

/** 第 [depth] 层的滚动位置（见 [ToolScaffold] 的 depth）。外面几层的留着，退回去时还用；里面的退出来就丢掉，下次进去从头开始。 */
@Composable
private fun rememberPageScroll(depth: Int): ScrollState {
    var scroll = key(0) { rememberScrollState() }
    for (d in 1..depth) scroll = key(d) { rememberScrollState() }
    return scroll
}

/** 内容列现在用的滚动位置。[SwapPane] 靠它知道自己离场时滚动位置是不是换了一层。不在 [ToolScaffold] 里时是 null。 */
internal val LocalPageScroll = compositionLocalOf<ScrollState?> { null }

/**
 * 顶栏、底部操作行各占掉的高度（像素）。操作行总浮在滚动区上面，顶栏只在模糊时浮在上面。
 * 由 [ScrollingBody] 在测量时写入，内容列的上下留白、顶边过渡带和 [VisibleViewport] 读。
 */
@Stable
private class FloatingBarSpace {
    /** 顶栏：状态栏下面的 20 留白 + 按钮和标题那一行。 */
    val topBar = mutableIntStateOf(0)

    /** 底部操作行：按钮 + 离底边的 20 + 手势条（键盘弹出时不含键盘）。 */
    var barPx by mutableIntStateOf(0)
    var gapPx by mutableIntStateOf(0)

    /** 内容列底部被操作行挡住、要留出来的高度；没有操作行时为 0（底部留白另算）。 */
    val obscuredPx: Int get() = if (barPx > 0) barPx + gapPx else 0

    /** 内容列不滚动时一屏里能用的高度：滚动区去掉顶栏、上下留白和操作行。[contentRoom] 写，[FillViewport] 读。 */
    var roomPx by mutableIntStateOf(0)
}

/** 内容里的 [FillViewport] 从这里拿一屏的高度和块间距。 */
private val LocalBarSpace = staticCompositionLocalOf<FloatingBarSpace?> { null }

/**
 * 记下内容列一屏里能用的高度（[FloatingBarSpace.roomPx]），放在内容列所有留白的里面。
 * 滚动区把视口高度当最小高度传下来，一路减掉留白，到这里正好是这个数；在量内容之前写好。
 */
private fun Modifier.contentRoom(space: FloatingBarSpace): Modifier =
    layout { measurable, constraints ->
        space.roomPx = constraints.minHeight
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }

/**
 * 把 [ToolScaffold] 的内容撑满一屏：[below] 的几块照自己的高度排，[stretch] 占掉一屏里剩下的高度，
 * 最后一块正好落在操作行上方（键盘这类要用手指够的东西放在 [below] 的最后）。
 * 内容本来就比一屏高时（窄屏大字）[stretch] 保持自己的高度，整页照常滚动。
 *
 * [stretch] 拿到的是最小高度，里面的内容自己决定在多出来的高度里怎么放。各块之间是骨架的块间距。
 * 要直接放在内容列里，并且是里面唯一的一块；不在 [ToolScaffold] 里时（预览）[stretch] 不撑高。
 */
@Composable
fun FillViewport(stretch: @Composable () -> Unit, modifier: Modifier = Modifier, below: @Composable () -> Unit) {
    val space = LocalBarSpace.current
    Layout(contents = listOf(stretch, below), modifier = modifier) { (stretchMeasurables, belowMeasurables), constraints ->
        val gap = space?.gapPx ?: 0
        val loose = constraints.copy(minHeight = 0)
        val rest = belowMeasurables.map { it.measure(loose) }
        val restHeight = rest.sumOf { it.height + gap }
        val room = ((space?.roomPx ?: 0) - restHeight).coerceIn(0, loose.maxHeight)
        val tops = stretchMeasurables.map { it.measure(loose.copy(minHeight = room)) }
        val topHeight = tops.maxOfOrNull { it.height } ?: 0
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else (tops + rest).maxOfOrNull { it.width } ?: 0
        layout(width, topHeight + restHeight) {
            tops.forEach { it.placeRelative(0, 0) }
            var y = topHeight
            rest.forEach {
                y += gap
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}

/**
 * 顶栏浮在内容上面时（模糊时）内容列的上留白，放在 verticalScroll 里面（跟着滚动）：顶栏的实测高度（[FloatingBarSpace.topBar]），在测量阶段读。
 * 再加上里面 sectionGap 的上内边距，静止时内容在顶栏下面 sectionGap 处，和顶栏不浮在内容上面时一样。
 */
private fun Modifier.topSpace(space: FloatingBarSpace): Modifier =
    layout { measurable, constraints ->
        val top = space.topBar.intValue
        val placeable = measurable.measure(constraints.offset(vertical = -top))
        layout(placeable.width, constraints.constrainHeight(placeable.height + top)) {
            placeable.placeRelative(0, top)
        }
    }

/**
 * 内容列的底部留白，放在 verticalScroll 里面（留白也能滚动）：
 * 有操作行时是操作行占掉的高度 + 块间距（[FloatingBarSpace.obscuredPx]），经 [padding] 平滑过渡，在测量阶段读，
 * 过渡的每一帧只重新排这一层（里面的内容列约束不变，不重新测量），不重组；
 * 没有时是手势条（[bottomInsets]）+ 20，和四周留白一样。
 */
private fun Modifier.bottomSpace(padding: SmoothPx, hasBar: Boolean, bottomInsets: WindowInsets): Modifier =
    if (hasBar) {
        layout { measurable, constraints ->
            val extra = padding.current()
            val placeable = measurable.measure(constraints.offset(vertical = -extra))
            layout(placeable.width, constraints.constrainHeight(placeable.height + extra)) {
                placeable.placeRelative(0, 0)
            }
        }
    } else {
        windowInsetsPadding(bottomInsets).padding(bottom = ToolboxDimens.ScreenPadding)
    }

/**
 * 在测量阶段跟随一个像素值（操作行占掉的高度、次要按钮的宽度），并让它用 [dev.toolbox.ui.theme.ToolboxMotion.layoutChange]
 * 平滑地过渡到新值。目标在测量时写入（[setTarget] / [follow]），过渡中的值也在测量时读（[current]）：
 * 只触发重新排版，不重组。第一次的值直接到位，不从 0 长出来；「减少动态效果」时一律直接到位。
 * 用 [rememberSmoothPx] 创建。
 */
@Stable
internal class SmoothPx {
    internal val value = Animatable(0f)
    internal val target = mutableIntStateOf(UNSET)
    private var lastTarget = UNSET

    /** 已经有过一个值（之后的变化才做过渡）。 */
    internal var started = false
    internal var reduced = false

    /** 正在过渡。只在过渡开始、结束时变，组合阶段可以读。 */
    var running by mutableStateOf(false)
        internal set

    /** 记下要到的值（测量阶段调用）。 */
    fun setTarget(px: Int) {
        if (px == lastTarget) return
        lastTarget = px
        target.intValue = px
    }

    /** 这一帧该用的值（测量阶段读）。 */
    fun current(): Int = if (reduced || !started) target.intValue.coerceAtLeast(0) else value.value.roundToInt()

    /** [setTarget] 并返回这一帧该用的值；目标和读值在同一次测量里时用它。 */
    fun follow(px: Int): Int {
        setTarget(px)
        return if (reduced || !started) px else value.value.roundToInt()
    }

    private companion object {
        const val UNSET = -1
    }
}

@Composable
internal fun rememberSmoothPx(): SmoothPx {
    val motion = ToolboxTheme.motion
    val smooth = remember { SmoothPx() }
    smooth.reduced = motion.reduced
    LaunchedEffect(smooth, motion.reduced) {
        snapshotFlow { smooth.target.intValue }.collectLatest { px ->
            if (px < 0) return@collectLatest
            if (!smooth.started || motion.reduced) {
                smooth.value.snapTo(px.toFloat())
                smooth.started = true
                return@collectLatest
            }
            smooth.running = true
            try {
                smooth.value.animateTo(px.toFloat(), motion.layoutChange())
            } finally {
                smooth.running = false
            }
        }
    }
    return smooth
}

/**
 * 滚动视野里真正看得清的部分：上边缘去掉顶边过渡带（模糊时连同浮在上面的顶栏，[ScrollEdge.coveredPx]），下边缘到操作行上方为止。
 * 要带进视野的东西（获得焦点的输入框）滚到完整露在这一段里为止，不会停在顶栏后面、过渡带里或按钮后面。
 * 其余照 [parent]（系统默认的规则）。
 */
private class VisibleViewport(
    private val parent: BringIntoViewSpec,
    private val space: FloatingBarSpace,
    private val fadePx: Float,
    private val overhangPx: Float,
    private val blur: Boolean,
) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        // 不模糊时顶栏不在滚动区上面，盖住上沿的只有淡出带
        val bar = if (blur) space.topBar.intValue.toFloat() else 0f
        val top = ScrollEdge.coveredPx(bar, fadePx, overhangPx, blur)
        return parent.calculateScrollDistance(offset - top, size, (containerSize - top - space.obscuredPx).coerceAtLeast(0f))
    }
}

@Preview(name = "顶栏 · 长标题", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ToolTopBarLongTitlePreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolTopBar("xiaomi.sensor.aod.ambient_light_and_proximity_fusion Non-wakeup", {}, "返回", onInfo = {}, infoContentDescription = "说明")
            ToolTopBar("qti.sensor.amd_lite", {}, "返回")
            ToolTopBar("加速度计", {}, "返回", onInfo = {}, infoContentDescription = "说明")
        }
    }
}

@Preview(name = "工具页骨架", widthDp = 390, heightDp = 844)
@Composable
private fun ToolScaffoldPreview() {
    ToolboxTheme(reducedMotion = true) {
        var info by remember { mutableStateOf(false) }
        val category = ToolboxTheme.categories.motion
        ToolScaffold(
            title = "水平仪",
            onBack = {},
            backContentDescription = "返回",
            onInfo = { info = true },
            infoContentDescription = "查看说明卡",
            bottomBar = {
                ToolActionRow(
                    primary = { PrimaryActionButton("锁定读数", {}) },
                    secondary = { SecondaryActionButton("置零", {}) },
                )
            },
            overlay = {
                InfoSheet(
                    visible = info,
                    onDismiss = { info = false },
                    accentColor = category.container,
                    title = "照度计",
                    what = "测量环境光的强度，单位为 lx。",
                    principle = "光线传感器测量照到手机上的光线，换算为照度。",
                    usage = "屏幕朝向光源，不要遮挡传感器。",
                )
            },
        ) {
            InstrumentStage(category.container) {
                StatusChip("未水平", Modifier.align(Alignment.TopStart).padding(18.dp))
            }
            ReadingCardRow {
                ReadingCard("倾角", "1.2°", size = ReadingCardSize.Large)
                ReadingCard("左右 X", "+0.8°", size = ReadingCardSize.Large)
                ReadingCard("前后 Y", "−0.9°", size = ReadingCardSize.Large)
            }
        }
    }
}
