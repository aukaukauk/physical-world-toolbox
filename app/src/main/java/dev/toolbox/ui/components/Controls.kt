package dev.toolbox.ui.components

import android.icu.text.BreakIterator
import android.icu.util.ULocale
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLocaleList
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ParagraphIntrinsics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.LocalToolboxHaptics
import dev.toolbox.ui.haptics.SelectionHaptic
import dev.toolbox.ui.haptics.rememberChangeHaptic
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.addSmoothRoundRect
import dev.toolbox.ui.theme.headingLineBreak
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.floor
import kotlin.math.min

/**
 * 工具页的白色控件卡（v2 稿 ToolExposure / ToolStrobe / ToolColorGen）：圆角 28、内边距 16、块间距 10。
 * [title] 是左上角的 15 / 800 标题（「ISO」「光源」「预设」），[trailing] 放在标题右边（例如当前值）。
 * 里面放 [OptionGroup]、[SwatchPicker]、[StepperRow] 等。
 *
 * 选项自己就说得清是什么的卡片不写标题（「正弦 / 方波」「2/4 · 3/4」），这时把名称传给 [description]：
 * 屏幕上不显示，读屏在念里面的控件之前先念它。
 */
@Composable
fun ControlCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    description: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.tile)
            // 里面的行滑上来补位、换成矮一点的内容时，伸到卡片外面的那截裁掉。按矩形裁就够，不用描圆角
            .clipToBounds()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (title != null || trailing != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (title != null) {
                    Text(
                        title,
                        style = ToolboxTheme.typography.secondaryButton,
                        color = ToolboxTheme.colors.ink,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                }
                trailing?.invoke()
            }
        }
        content()
    }
}

/**
 * 步进器一行（v2 稿曝光表的光圈、颜色发生器的亮度）：`−  数值 / 说明  +`。
 * 数值自己带着单位、卡片标题已经说清是什么的，[caption] 传 null，中间只有数值。
 * 两边是 56 dp 的深色圆按钮，中间数值（默认 44 sp，放不下自动缩小）和说明（13 / 700）。
 *
 * - **长按连续增减**：按下立即走一步，按住 0.4 s 后开始连续走，越按越快（间隔 100 ms 逐步缩到 30 ms）。
 *   页面只管在回调里加减并夹到范围内；到头时把 [canDecrement] / [canIncrement] 设为 false，按钮变灰、连发停止。
 * - 读屏：两个按钮是「减小」「增大」（可改），中间的数值和说明合成一句，变化时自动播报（liveRegion）。
 * - 放在白卡片里用默认颜色；放在分类色主读数区里（节拍器）时把 [valueStyle] 换成
 *   [dev.toolbox.ui.theme.ToolboxTypography.readingStepperLarge]、[captionColor] 换成分类的 `onContainerSecondary`。
 * - **直接输入**：给了 [onValueClick] 时中间的数值可以点，页面在里面打开数字键盘（[NumberPadState.open]），
 *   并把正在输入的字符传给 [entry]。输入时数值原位换成浅底里的数字，[entryUnit] 跟在浅底外面，
 *   两边的按钮变灰（改完再按）。范围很小、或者只有固定几档的量不用给。
 *
 * @param entry 正在输入的字符（[NumberPadState.entryFor]）；为 null 是平时。
 * @param entryUnit 输入时跟在数字后面的单位；[value] 里带着单位的传同一个单位，例如「dB」。
 */
@Composable
fun StepperRow(
    value: String,
    caption: String?,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    modifier: Modifier = Modifier,
    canDecrement: Boolean = true,
    canIncrement: Boolean = true,
    valueStyle: TextStyle = ToolboxTheme.typography.readingStepper,
    valueColor: Color = ToolboxTheme.colors.ink,
    captionColor: Color = ToolboxTheme.colors.inkSecondary,
    decrementContentDescription: String = stringResource(R.string.ui_decrease),
    incrementContentDescription: String = stringResource(R.string.ui_increase),
    entry: NumberEntry? = null,
    entryUnit: String? = null,
    onValueClick: (() -> Unit)? = null,
    onInk: Boolean = false,
) {
    // 每走一格（显示的值真的变了）一下；到头了值不变就不振。长按连发时由触感入口限到最密 50 ms 一下
    val stepHaptic = rememberChangeHaptic(value, HapticKind.STEP, "StepperRow")
    val entering = stringResource(R.string.ui_number_entering)
    val editLabel = stringResource(R.string.ui_number_edit)
    // 开始输入时把这一行滚到键盘上方
    val reveal = rememberEntryReveal(entry != null)
    Row(
        modifier = modifier.fillMaxWidth().bringIntoViewRequester(reveal),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton(ToolboxIcons.Minus, decrementContentDescription, canDecrement && entry == null, onInk = onInk) {
            stepHaptic.noteAction()
            onDecrement()
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .then(
                    when {
                        entry != null -> Modifier.entrySemantics(entry, entryUnit, listOfNotNull(entering, caption).joinToString("，"))
                        onValueClick != null ->
                            Modifier
                                .clickable(onClickLabel = editLabel, role = Role.Button, onClick = onValueClick)
                                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                        else -> Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    },
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (entry != null) {
                InlineNumberEntry(entry, entryUnit, style = valueStyle, color = valueColor)
            } else {
                NumericText(value, style = valueStyle, color = valueColor, textAlign = TextAlign.Center)
            }
            // 说明那一行出现、消失时连同间距一起展开、收起，数字和下面的卡片不跳
            val lastCaption = rememberLastNonNull(caption).orEmpty()
            ExpandingBelow(visible = caption != null, gap = 2.dp) {
                Text(lastCaption, style = ToolboxTheme.typography.sectionLabel, color = captionColor, textAlign = TextAlign.Center)
            }
        }
        StepButton(ToolboxIcons.Plus, incrementContentDescription, canIncrement && entry == null, onInk = onInk) {
            stepHaptic.noteAction()
            onIncrement()
        }
    }
}

/**
 * 一张矮的白卡片，里面「−  数值  +」，按钮没有底色。和选项组并排放、或者只调一个不太重要的数时用；
 * 长按连发、每走一格一下触感与 [StepperRow] 相同。
 */
@Composable
fun PlainStepper(
    value: String,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    modifier: Modifier = Modifier,
    canDecrement: Boolean = true,
    canIncrement: Boolean = true,
    decrementContentDescription: String = stringResource(R.string.ui_decrease),
    incrementContentDescription: String = stringResource(R.string.ui_increase),
) {
    val stepHaptic = rememberChangeHaptic(value, HapticKind.STEP, "PlainStepper")
    Row(
        modifier = modifier.background(ToolboxTheme.colors.card, ToolboxTheme.shapes.pill),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton(ToolboxIcons.Minus, decrementContentDescription, canDecrement, CompactStepSize, 20.dp, plain = true) {
            stepHaptic.noteAction()
            onDecrement()
        }
        NumericText(
            value,
            style = ToolboxTheme.typography.readingRow,
            color = ToolboxTheme.colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        StepButton(ToolboxIcons.Plus, incrementContentDescription, canIncrement, CompactStepSize, 20.dp, plain = true) {
            stepHaptic.noteAction()
            onIncrement()
        }
    }
}

private val CompactStepSize = ToolboxDimens.MinTouchTarget

/** 长按连发：按住多久开始连发、起始间隔、最短间隔。 */
private const val RepeatDelayMillis = 400L
private const val RepeatStartMillis = 100L
private const val RepeatFastestMillis = 30L

@Composable
private fun StepButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    size: Dp = 56.dp,
    iconSize: Dp = 26.dp,
    onInk: Boolean = false,
    plain: Boolean = false,
    onStep: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val step by rememberUpdatedState(onStep)
    val isEnabled by rememberUpdatedState(enabled)
    val interaction = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val bg by animateColorAsState(if (plain) Color.Transparent else stepContainer(enabled, onInk), ToolboxTheme.motion.controlColor(), label = "step-bg")
    // 图标和底色一起渐变，不要底色在变、图标先跳
    val ink = if (plain) (if (enabled) colors.ink else colors.track) else stepContent(enabled, onInk)
    val fg by animateColorAsState(ink, ToolboxTheme.motion.controlColor(), label = "step-fg")
    Box(
        modifier = Modifier
            .size(size)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
                if (!enabled) disabled()
                onClick {
                    if (isEnabled) step()
                    isEnabled
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (!isEnabled) return@awaitEachGesture
                    down.consume()
                    val press = PressInteraction.Press(down.position)
                    interaction.tryEmit(press)
                    step()
                    val repeater = scope.launch {
                        delay(RepeatDelayMillis)
                        var interval = RepeatStartMillis
                        while (isActive && isEnabled) {
                            step()
                            delay(interval)
                            interval = (interval * 0.85f).toLong().coerceAtLeast(RepeatFastestMillis)
                        }
                    }
                    val up = waitForUpOrCancellation()
                    repeater.cancel()
                    interaction.tryEmit(if (up != null) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                }
            }
            .pressScale(interaction)
            .background(bg, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(iconSize))
    }
}

/** 步进按钮的底色：浅色页面上深底；深色卡片上（[ToolSheet]）反过来，白底。 */
@Composable
private fun stepContainer(enabled: Boolean, onInk: Boolean): Color = with(ToolboxTheme.colors) {
    if (onInk) (if (enabled) card else trackOnInk) else (if (enabled) inkFill else track)
}

@Composable
private fun stepContent(enabled: Boolean, onInk: Boolean): Color = with(ToolboxTheme.colors) {
    if (onInk) (if (enabled) ink else onInkSecondary) else (if (enabled) this.onInk else inkSecondary)
}

/**
 * 选项组（v2 稿曝光表的 ISO）：浅灰底槽里一排等宽小胶囊，单选，选中的深底白字。
 *
 * 和 [SegmentedToggle] 是同一个组件的两种用法，画法共用：
 * - [SegmentedToggle]：切换整块视图（工具 / 数据源、磁北 / 真北），读屏角色是 Tab，字 15 / 700。
 * - [OptionGroup]：选一个参数值，读屏角色是单选按钮，字 14 / 700。
 * 原型的胶囊高 38，这里和分段切换一样做 40（每格可点区域 48，底槽内边距 4）。
 * 各格等宽：标签里最长的词放不下时整行一起缩小字号，中文放不下时平均分行（见 [SegmentRow]）。
 * 文字宽度差别很大、等宽放不下的一组用 [ScrollingOptionGroup]。
 */
@Composable
fun OptionGroup(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    disabledIndices: Set<Int> = emptySet(),
) {
    SegmentRow(
        labels = labels,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        disabledIndices = disabledIndices,
        textStyle = ToolboxTheme.typography.segment.copy(fontSize = ToolboxTheme.typography.bodyStrong.fontSize),
        role = Role.RadioButton,
        hapticOrigin = "OptionGroup",
    )
}

/**
 * 放在白卡片里的图标选项组（节拍器的细分）：几个等宽的浅色格子，选中的一格深底白字；点、拖、触感和 [OptionGroup] 一样。
 *
 * @param icons 每格的图标，按 [IconOptionSize] 显示；[labels] 和它一一对应，只给读屏念。
 */
@Composable
fun IconOptionRow(
    icons: List<ImageVector>,
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = ToolboxTheme.shapes.tile
    Box(modifier) {
        // 格子的底单独铺在下面，选中块在上面滑
        Row(Modifier.matchParentSize()) {
            for (i in icons.indices) {
                Spacer(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = if (i == 0) 0.dp else IconCellGap / 2, end = if (i == icons.lastIndex) 0.dp else IconCellGap / 2)
                        .background(ToolboxTheme.colors.background, shape),
                )
            }
        }
        SegmentRow(
            labels = labels,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            modifier = Modifier,
            disabledIndices = emptySet(),
            textStyle = ToolboxTheme.typography.segment,
            role = Role.RadioButton,
            hapticOrigin = "IconOptionRow",
            icons = icons,
            look = SegmentLook(Color.Transparent, shape, inset = 0.dp, halfGap = IconCellGap / 2, cellHeight = 52.dp, iconSize = IconOptionSize),
        )
    }
}

/**
 * 放在白卡片里、各自开关的几个图标按钮（节拍器的声音、振动），平分整宽：关着的是浅底，开着的深底白字。
 * 不带触感：要不要振由页面定。
 */
@Composable
fun IconToggleRow(
    icons: List<ImageVector>,
    labels: List<String>,
    checked: List<Boolean>,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val shape = ToolboxTheme.shapes.tile
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(IconCellGap)) {
        icons.forEachIndexed { i, icon ->
            val on = animateFloatAsState(if (checked[i]) 1f else 0f, motion.controlColor(), label = "icon-toggle")
            val painter = rememberVectorPainter(icon)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .toggleable(
                        value = checked[i],
                        interactionSource = remember { MutableInteractionSource() },
                        indication = PressScaleIndication,
                        role = Role.Switch,
                        onValueChange = { onToggle(i) },
                    )
                    .semantics { contentDescription = labels[i] }
                    .height(IconToggleHeight)
                    .clip(shape)
                    .drawBehind { drawRect(lerp(colors.background, colors.inkFill, on.value)) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(IconToggleSize).drawBehind {
                        with(painter) { draw(size, colorFilter = ColorFilter.tint(lerp(colors.ink, colors.onInk, on.value))) }
                    },
                )
            }
        }
    }
}

/** 卡片里相邻两格之间。 */
private val IconCellGap = 8.dp

/** 音符这类横着排开的图形要大一些才看得清。 */
private val IconOptionSize = 40.dp
private val IconToggleHeight = 48.dp
private val IconToggleSize = 26.dp

/**
 * 选项多、一排等宽格子装不下时用的选项组（记录详情页切换看哪一列）：画法和 [OptionGroup] 一样，
 * 但每格按文字的宽度、文字不折行，一排放不下就横向滚动；放得下时把多出来的宽度平分给各格，铺满底槽。
 *
 * - 选中的格子不在可见范围里（或者压在两端的渐隐里）时滚到完整看得见。第一次显示时直接定位过去
 *   （不让人看到它滑过去），之后跟着选中项滑；本来就看得见（包括恢复出来的滚动位置）时不动。
 * - 哪一边还能滑，那一边就有一段 [OptionFade.Width] 宽的渐隐，盖进被裁的那一格，看得出后面还有；滚到头的那一边没有，
 *   放得下时两边都没有。
 *
 * @param descriptions 读屏念的名称；[labels] 是缩短过的时候传完整的名称，默认就念 [labels]。
 */
@Composable
fun ScrollingOptionGroup(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    descriptions: List<String> = labels,
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val textStyle = ToolboxTheme.typography.segment.copy(fontSize = ToolboxTheme.typography.bodyStrong.fontSize)
    val scroll = rememberScrollState()
    val selectionHaptic = rememberSelectionHaptic(selectedIndex, "ScrollingOptionGroup")
    // 各格在这一排里的起点和终点（像素），排版时写、滚动时读
    val edges = remember { CellEdges() }
    val density = LocalDensity.current
    LaunchedEffect(selectedIndex) {
        // 还没排过版（边界是空的）：等这一帧排完再定位
        if (edges.end(selectedIndex) == null) withFrameNanos { }
        val start = edges.start(selectedIndex) ?: return@LaunchedEffect
        val end = edges.end(selectedIndex) ?: return@LaunchedEffect
        // 第一次定位是刚显示出来的时候：直接跳过去，打开页面时不该看到它滑过去
        val first = !edges.positioned
        edges.positioned = true
        val target = OptionFade.scrollTarget(
            start = start,
            end = end,
            value = scroll.value,
            maxValue = scroll.maxValue,
            viewport = edges.total - scroll.maxValue,
            insetPx = with(density) { OptionFade.Width.roundToPx() },
        ) ?: return@LaunchedEffect
        if (first || motion.reduced) scroll.scrollTo(target) else scroll.animateScrollTo(target)
    }
    // 选中块和分段切换一样滑过去（不跟手：这里横向手势是滚动）。它画在滚动的内容里，跟着内容走，滚出底槽的部分被裁掉
    val shape = ToolboxTheme.shapes.pill
    val indicator = rememberSegmentIndicator(selectedIndex, labels.size)
    val spans = remember { SegmentSpans() }
    spans.ensureCount(labels.size)
    Layout(
        content = {
            labels.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val interaction = remember { MutableInteractionSource() }
                LaunchedEffect(interaction, index) { interaction.interactions.collect { indicator.onInteraction(index, it) } }
                val still = remember(indicator, index) { { indicator.selected == index } }
                val fg = remember(indicator, index, colors.ink, colors.onInk) {
                    indicator.contentColor(index, { colors.ink }, colors.onInk)
                }
                val description = descriptions.getOrElse(index) { label }
                Box(
                    modifier = Modifier
                        .widthIn(min = 48.dp)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                            interactionSource = interaction,
                            indication = null,
                            onClick = {
                                selectionHaptic.noteTap(index, selectedIndex)
                                onSelect(index)
                            },
                        )
                        .semantics { contentDescription = description }
                        // 底槽内边距 4 dp，相邻两格之间也是 4 dp（各让 2 dp）
                        .padding(
                            start = if (index == 0) 4.dp else 2.dp,
                            end = if (index == labels.lastIndex) 4.dp else 2.dp,
                            top = 4.dp,
                            bottom = 4.dp,
                        )
                        .onPlaced { spans.record(index, it) }
                        .pressScale(interaction, still)
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = label,
                        style = textStyle,
                        color = fg,
                        maxLines = 1,
                        softWrap = false,
                        // 读屏念外层的完整名称，不再念一遍缩短的
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.track)
            // 两端渐隐：在滚动之外画（视口坐标，不跟着内容走），盖在滚动的内容和选中块上面。
            // 盖的是底槽色：和把内容按透明度淡掉看起来一样，不用离屏合成，也不会把底槽本身淡掉
            .drawWithCache {
                val fade = OptionFade.Width.toPx().coerceAtMost(size.width / 2f)
                val ramp = ScrollEdge.Ramp.toPx()
                val clear = colors.track.copy(alpha = 0f)
                val leftBrush = Brush.horizontalGradient(listOf(colors.track, clear), startX = 0f, endX = fade)
                val rightBrush = Brush.horizontalGradient(listOf(clear, colors.track), startX = size.width - fade, endX = size.width)
                val band = Size(fade, size.height)
                val rightAt = Offset(size.width - fade, 0f)
                onDrawWithContent {
                    drawContent()
                    // 滚动位置在绘制阶段读：滚动时只重画这一层。两边分开取，滚动中每帧不新建对象
                    val value = scroll.value
                    val maxValue = scroll.maxValue
                    val startAlpha = OptionFade.startAlpha(value, maxValue, ramp)
                    val endAlpha = OptionFade.endAlpha(value, maxValue, ramp)
                    // 从右往左排时，滚动的起点在右边
                    val rtl = layoutDirection == LayoutDirection.Rtl
                    val left = if (rtl) endAlpha else startAlpha
                    val right = if (rtl) startAlpha else endAlpha
                    if (left > 0f) drawRect(leftBrush, size = band, alpha = left)
                    if (right > 0f) drawRect(rightBrush, topLeft = rightAt, size = band, alpha = right)
                }
            }
            .horizontalScroll(scroll)
            .drawBehind { drawSegmentIndicator(indicator, spans, colors.inkFill, shape) }
            .selectableGroup(),
    ) { measurables, constraints ->
        // 横向滚动把最大宽度放开成无限，最小宽度还是外面给的（fillMaxWidth）：它就是看得见的那一段的宽度
        val viewport = constraints.minWidth
        val natural = IntArray(measurables.size) { measurables[it].maxIntrinsicWidth(Constraints.Infinity) }
        val total = natural.sum()
        // 放得下：多出来的宽度平分（除不尽的几个像素给前面几格）
        val spare = (viewport - total).coerceAtLeast(0)
        val share = if (measurables.isEmpty()) 0 else spare / measurables.size
        val leftover = spare - share * measurables.size
        val widths = IntArray(measurables.size) { natural[it] + share + if (it < leftover) 1 else 0 }
        var height = 48.dp.roundToPx()
        measurables.forEachIndexed { i, m -> height = maxOf(height, m.maxIntrinsicHeight(widths[i])) }
        val placeables = measurables.mapIndexed { i, m -> m.measure(Constraints.fixed(widths[i], height)) }
        edges.set(widths)
        layout(maxOf(widths.sum(), viewport), height) {
            var x = 0
            placeables.forEach { p ->
                p.placeRelative(x, 0)
                x += p.width
            }
        }
    }
}

/**
 * [ScrollingOptionGroup] 两端的渐隐。纯函数部分有单元测试。
 */
internal object OptionFade {
    /** 渐隐带的宽度：要盖进被裁那一格的文字里，看得出它是淡出去的；只盖底槽的空白看不出来。 */
    val Width = 24.dp

    /**
     * 起始边、末尾边（从左往右排时就是左、右）渐隐的浓度：那一边还能滚多远，按 [ScrollEdge.strength] 在 [rampPx] 里从 0 渐到 1。
     * 滚到头的那一边是 0；内容放得下（[maxValue] 为 0）时两边都是 0。[value] 和 [maxValue] 是 `ScrollState` 的。
     *
     * 绘制时用 [startAlpha]、[endAlpha] 分开取：滚动中每帧都要算，返回 Pair 每次要新建一个对象、装箱两个 Float。
     */
    fun alphas(value: Int, maxValue: Int, rampPx: Float): Pair<Float, Float> =
        startAlpha(value, maxValue, rampPx) to endAlpha(value, maxValue, rampPx)

    /** 起始边渐隐的浓度：已经滚过的距离，见 [alphas]。 */
    fun startAlpha(value: Int, maxValue: Int, rampPx: Float): Float =
        if (maxValue <= 0) 0f else ScrollEdge.strength(value.coerceIn(0, maxValue).toFloat(), rampPx)

    /** 末尾边渐隐的浓度：剩下还能滚的距离，见 [alphas]。 */
    fun endAlpha(value: Int, maxValue: Int, rampPx: Float): Float =
        if (maxValue <= 0) 0f else ScrollEdge.strength((maxValue - value.coerceIn(0, maxValue)).toFloat(), rampPx)

    /**
     * 让 [start]..[end] 那一格（像素，从这一排的起点算）完整看得见、并且落在两端 [insetPx] 宽的渐隐带以外，要滚到哪里；
     * 已经是这样时返回 null（不动）。选中块不会压在渐隐里淡掉，旁边那一格露在渐隐里，看得出还能滑。
     *
     * 视口放不下这一格加两段渐隐时让得少一点，格子比视口还宽时对齐它的起点。结果夹在 0..[maxValue] 里：
     * 滚到头的那一边没有渐隐，格子自然贴边。[value]、[maxValue] 是 `ScrollState` 的，[viewport] 是看得见的宽度。
     */
    fun scrollTarget(start: Int, end: Int, value: Int, maxValue: Int, viewport: Int, insetPx: Int): Int? {
        val width = end - start
        val inset = insetPx.coerceAtMost(((viewport - width) / 2).coerceAtLeast(0))
        val target = when {
            width > viewport -> start
            start < value + inset -> start - inset
            end > value + viewport - inset -> end - viewport + inset
            else -> return null
        }.coerceIn(0, maxValue.coerceAtLeast(0))
        return if (target == value) null else target
    }
}

/** [ScrollingOptionGroup] 各格的左右边界（像素，从这一排的起点算）。排版时写，滚动时读，都在主线程。 */
private class CellEdges {
    private var ends = IntArray(0)

    /** 已经按选中项定位过一次（第一次定位不带动画）。 */
    var positioned = false

    val total: Int get() = ends.lastOrNull() ?: 0

    fun set(widths: IntArray) {
        var x = 0
        ends = IntArray(widths.size) { x += widths[it]; x }
    }

    fun start(index: Int): Int? = if (index in ends.indices) (if (index == 0) 0 else ends[index - 1]) else null

    fun end(index: Int): Int? = ends.getOrNull(index)
}

/**
 * 色块选择（v2 稿颜色发生器的预设色）：[columns] 列的色块网格，色块高 44、平滑圆角 14，
 * 内侧一圈 2 dp 的浅灰描边（白色色块在白卡片上才看得见），选中的外面再套一圈 3 dp 的深色环。
 * 每格的可点区域包含一半间距，窄屏下也不小于 48 dp 高；读屏念 [contentDescriptions] 里对应的名字和选中状态。
 *
 * 选项组的「色块版」：和 [OptionGroup] 一样是单选。
 */
@Composable
fun SwatchPicker(
    colors: List<Color>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    contentDescriptions: List<String>,
    modifier: Modifier = Modifier,
    columns: Int = 6,
) {
    val ink = ToolboxTheme.colors.ink
    val track = ToolboxTheme.colors.track
    val motion = ToolboxTheme.motion
    val selectionHaptic = rememberSelectionHaptic(selectedIndex, "SwatchPicker")
    // 每格左右各带 4 dp（半个间距）的透明触控边；整组向两边各伸出 4 dp，色块的外沿和卡片内容对齐
    Column(
        modifier = modifier
            .layout { measurable, constraints ->
                val extra = 8.dp.roundToPx()
                val p = measurable.measure(constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra))
                layout(p.width - extra, p.height) { p.place(-extra / 2, 0) }
            }
            .selectableGroup(),
    ) {
        colors.indices.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { i ->
                    val selected = i == selectedIndex
                    val ring by animateColorAsState(if (selected) ink else Color.Transparent, motion.controlColor(), label = "swatch-ring")
                    val interaction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                interactionSource = interaction,
                                indication = null,
                                onClick = {
                                    selectionHaptic.noteTap(i, selectedIndex)
                                    onSelect(i)
                                },
                            )
                            .semantics { contentDescription = contentDescriptions.getOrElse(i) { "" } }
                            .padding(4.dp)
                            .pressScale(interaction)
                            .height(44.dp)
                            // 三个平滑圆角的轮廓只在尺寸变了时重建；选中环的颜色在绘制阶段读，过渡中只重画
                            .drawWithCache {
                                val r = 14.dp.toPx()
                                val ringW = 3.dp.toPx()
                                val inner = 2.dp.toPx()
                                val w = size.width
                                val h = size.height
                                // 选中环：画在色块外面，占用透明触控边
                                val ringPath = Path().apply { addSmoothRoundRect(-ringW / 2f, -ringW / 2f, w + ringW / 2f, h + ringW / 2f, r + ringW / 2f) }
                                val fillPath = Path().apply { addSmoothRoundRect(0f, 0f, w, h, r) }
                                val innerPath = Path().apply { addSmoothRoundRect(inner / 2f, inner / 2f, w - inner / 2f, h - inner / 2f, r - inner / 2f) }
                                val ringStroke = Stroke(ringW)
                                val innerStroke = Stroke(inner)
                                onDrawBehind {
                                    drawPath(ringPath, ring, style = ringStroke)
                                    drawPath(fillPath, colors[i])
                                    drawPath(innerPath, track, style = innerStroke)
                                }
                            },
                    )
                }
                repeat(columns - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * 分段切换和选项组共用的画法：浅灰底槽，每格可点区域 48 高，胶囊 40 高，选中深底白字。
 *
 * 各格等宽。标签里最长的不可断段（「iBeacon」「CR+LF」「2.4 GHz」）在一格里放不下时，整行按最紧的那一格
 * 一起缩小字号（[SegmentFit]，1 sp 一档，最小 10 sp），几格的字一样大，不在字母中间断开。
 * 缩到 10 sp 也放不下的标签缩了照样断开，不算在内：整行不为它缩小（同一行里放得下的几格不跟着变小），它照旧换行。
 * 中文标签放不下时平均分行（「声音和 / 振动」），不剩单字。放得下时字号和 [textStyle] 一样。
 *
 * 字号在组合阶段按行宽算好再交给各格，所以外层是 [BoxWithConstraints]。它不支持被问固有尺寸：
 * **不要放进会问固有尺寸的父布局**（`IntrinsicSize`、按子项 `maxIntrinsicHeight` 排的自定义布局），否则运行时崩溃。
 */
@Composable
internal fun SegmentRow(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
    disabledIndices: Set<Int>,
    textStyle: TextStyle,
    role: Role,
    hapticOrigin: String,
    sharedSelectionHaptic: SelectionHaptic? = null,
    icons: List<ImageVector>? = null,
    look: SegmentLook = SegmentLook(ToolboxTheme.colors.track, ToolboxTheme.shapes.pill),
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    // 选中项真的变了才振（点已选中的、页面没接受的都不振）。调用方给了就用调用方的（见 SegmentedToggle 的说明）
    val selectionHaptic = sharedSelectionHaptic ?: rememberSelectionHaptic(selectedIndex, hapticOrigin)
    val haptics = LocalToolboxHaptics.current
    val indicator = rememberSegmentIndicator(selectedIndex, labels.size)
    val spans = remember { SegmentSpans() }
    spans.ensureCount(labels.size)
    val currentDisabled by rememberUpdatedState(disabledIndices)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentHaptics by rememberUpdatedState(haptics)
    val dragOrigin = "$hapticOrigin.drag"
    val density = LocalDensity.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val localeList = LocalLocaleList.current
    // 每个标签最长的不可断段按样式字号有多宽。和行宽无关，这几样不变就不重量。
    // 断点用 ICU 的断行规则找，和系统排版一致（「EAN-13」「SHA-256」是一整段）。不用 ParagraphIntrinsics 的 minIntrinsicWidth：
    // 它用 java.text 的断行，在手机上背后也是 ICU，在 JVM 上（截图）却是 JDK 自己的规则，会在「EAN-」后面断开，截图和真机对不上
    val longestRunsPx = remember(labels, textStyle, density, fontFamilyResolver, localeList) {
        val locale = (textStyle.localeList ?: localeList).firstOrNull()?.platformLocale ?: Locale.getDefault()
        val breaks = BreakIterator.getLineInstance(ULocale.forLocale(locale))
        labels.map { label ->
            breaks.setText(label)
            SegmentFit.runs(label, breaks.boundaries()).maxOfOrNull { run ->
                ParagraphIntrinsics(
                    text = run,
                    style = textStyle,
                    annotations = emptyList(),
                    density = density,
                    fontFamilyResolver = fontFamilyResolver,
                    placeholders = emptyList(),
                    softWrap = false,
                    defaultLocaleList = localeList,
                ).maxIntrinsicWidth
            } ?: 0f
        }
    }
    // 调用方的修饰符和读屏的分组放在外层：各格在读屏里仍是它的直接子项，和以前一样
    BoxWithConstraints(modifier.fillMaxWidth().selectableGroup()) {
        val rowWidthPx = constraints.maxWidth
        val cellStyle = remember(textStyle, longestRunsPx, rowWidthPx, labels.size, density) {
            segmentCellStyle(textStyle, longestRunsPx, rowWidthPx, labels.size, density)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(look.container, look.shape)
                // 选中块画在底槽上、各格文字下面，位置在绘制阶段读
                .drawBehind { drawSegmentIndicator(indicator, spans, colors.inkFill, look.shape) }
                .segmentDrag(
                    state = indicator,
                    spans = spans,
                    disabled = { currentDisabled },
                    // 拖动途中每越过一格振一下（和点选同一种）；落位不再振，除非甩出去落到了另一格
                    onHover = { currentHaptics.perform(HapticKind.SELECTION, dragOrigin) },
                    onSettle = { target, lastHover ->
                        if (target != lastHover) currentHaptics.perform(HapticKind.SELECTION, dragOrigin)
                        // 松手落位才提交；拖动已经振过了，不让点选的触感再振一次
                        selectionHaptic.forget()
                        if (target != indicator.selected) currentOnSelect(target)
                    },
                )
                // 各格等高：按最高的一格。字号已经在上面定好，固有高度和实际排版一致
                .height(IntrinsicSize.Min),
        ) {
            labels.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val enabled = index !in disabledIndices
                val interaction = remember { MutableInteractionSource() }
                val still = remember(indicator, index) { { indicator.selected == index } }
                LaunchedEffect(interaction, index) { interaction.interactions.collect { indicator.onInteraction(index, it) } }
                // 没被选中块盖住时的颜色；被盖住多少就往白字插值多少（选中块滑过、拖过时跟着变）
                val base = animateColorAsState(
                    targetValue = if (enabled) colors.ink else colors.inkSecondary,
                    animationSpec = motion.controlColor(),
                    label = "segment-fg",
                )
                val fg = remember(indicator, index, base, colors.onInk) { indicator.contentColor(index, { base.value }, colors.onInk) }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = selected,
                            enabled = enabled,
                            role = role,
                            interactionSource = interaction,
                            indication = null,
                            onClick = {
                                selectionHaptic.noteTap(index, selectedIndex)
                                onSelect(index)
                            },
                        )
                        // 底槽内边距 4 dp，相邻两格之间也是 4 dp（各让 2 dp）
                        .padding(
                            start = if (index == 0) look.inset else look.halfGap,
                            end = if (index == labels.lastIndex) look.inset else look.halfGap,
                            top = look.inset,
                            bottom = look.inset,
                        )
                        // 胶囊的矩形，选中块按它走
                        .onPlaced { spans.record(index, it) }
                        .pressScale(interaction, still)
                        .heightIn(min = look.cellHeight)
                        // 图标不会折行，窄的时候让它占满一格
                        .padding(horizontal = if (icons == null) SegmentFit.CapsulePadding else 0.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (icons == null) {
                        BasicText(text = label, style = cellStyle, color = fg)
                    } else {
                        val painter = rememberVectorPainter(icons[index])
                        Box(
                            Modifier
                                .size(look.iconSize)
                                .semantics { contentDescription = label }
                                .drawBehind { with(painter) { draw(size, colorFilter = ColorFilter.tint(fg())) } },
                        )
                    }
                }
            }
        }
    }
}

/**
 * [SegmentRow] 的底和格子。默认是浅灰的胶囊底槽、40 高的格子、22 的图标。
 *
 * @property shape 底和选中块的形状。
 * @property inset 首尾两格的外侧和上下留多少。
 * @property halfGap 相邻两格之间留的一半。
 */
internal class SegmentLook(
    val container: Color,
    val shape: Shape,
    val inset: Dp = SegmentFit.TrackInset,
    val halfGap: Dp = SegmentFit.HalfGap,
    val cellHeight: Dp = 40.dp,
    val iconSize: Dp = 22.dp,
)

/** 断行迭代器在当前文字上的全部断点（含开头和末尾）。 */
private fun BreakIterator.boundaries(): IntArray {
    val out = ArrayList<Int>()
    var p = first()
    while (p != BreakIterator.DONE) {
        out += p
        p = next()
    }
    return out.toIntArray()
}

/**
 * [SegmentRow] 各格文字的样式：字号按 [SegmentFit] 选（放得下时原样用 [base] 的字号，不经过像素和 sp 的来回换算），
 * 居中，平均分行。行宽不限（放在横向滚动里）或字号不是 sp 时不缩小。
 */
private fun segmentCellStyle(base: TextStyle, longestRunsPx: List<Float>, rowWidthPx: Int, count: Int, density: Density): TextStyle {
    val fontSize = if (rowWidthPx == Constraints.Infinity || !base.fontSize.isSp) {
        base.fontSize
    } else {
        with(density) {
            val basePx = base.fontSize.toPx()
            val px = SegmentFit.fontSizePx(
                longestRunsPx = longestRunsPx,
                textWidthPx = SegmentFit.textWidthPx(rowWidthPx, count, density),
                basePx = basePx,
                minPx = SegmentFit.MinFontSize.toPx(),
                stepPx = SegmentFit.Step.toPx(),
            )
            if (px >= basePx) base.fontSize else px.toSp()
        }
    }
    return base.copy(fontSize = fontSize, textAlign = TextAlign.Center).headingLineBreak()
}

/**
 * [SegmentRow] 的整行字号。纯函数部分有单元测试。
 *
 * 各格等宽，标签长短不一。某个标签里最长的不可断段比一格的文字区还宽时，Android 只能在字母中间硬断（「iBeaco / n」），
 * 这一格还会把整行撑高。这时按最紧的那一格求缩小比例，整行用同一个字号，几格的字看起来一样大；
 * 缩到最小字号也放不下的那一格缩了也没用，不算在内。
 * 中文的不可断段只有一个字，几乎不会因此缩小；放不下时由平均分行折成两行。
 *
 * 不用 `TextAutoSize`：行按 `IntrinsicSize.Min` 让各格等高，带自动字号的文字被问固有高度时按缩小前的字号算，会把分段撑高；
 * 而且它看的是「溢出」，开着换行时硬断单词不算溢出。
 */
internal object SegmentFit {
    /** 底槽内边距：首尾两格的外侧和上下。 */
    val TrackInset = 4.dp

    /** 相邻两格之间 4 dp，各让一半。 */
    val HalfGap = 2.dp

    /** 胶囊左右的内边距。 */
    val CapsulePadding = 8.dp

    /** 最多缩到这个字号。缩到这里还放不下的标签整行不为它缩小，照旧换行，不裁字。 */
    val MinFontSize = 10.sp

    /** 缩小按整档走，一档 1 sp。 */
    val Step = 1.sp

    /**
     * 缩小时文字区少算的像素：字形宽度随字号不完全成正比（字距、取整），按比例缩完可能正好差一点，留一点余量免得又硬断。
     */
    const val MARGIN_PX = 1f

    /**
     * 按断行规则把 [text] 切成不可断的段（[boundaries] 是断点，含开头和末尾），去掉段尾的空白：
     * 排版时段尾的空格挂在行外，不占宽度。全是空白的段不算。纯函数，单元测试覆盖。
     */
    fun runs(text: String, boundaries: IntArray): List<String> =
        (1 until boundaries.size).mapNotNull { i ->
            text.substring(boundaries[i - 1], boundaries[i]).trimEnd().takeIf { it.isNotEmpty() }
        }

    /**
     * 一格文字的可用宽度（像素）：行宽 ÷ 格数，减去首尾那格的外边距（底槽内边距加半个间距；只有一格时两边都是底槽内边距）
     * 和胶囊左右内边距。中间各格两边都是半个间距，比首尾格宽一点，按首尾格算是取最紧的。
     *
     * 和实际排版的取整一致：行按权重分宽度时各格只差 1 px，取较窄的那个（向下取整）；各段内边距各自按 `roundToPx` 取整，
     * 和 `padding` 修饰符一样。
     */
    fun textWidthPx(rowWidthPx: Int, count: Int, density: Density): Float = with(density) {
        if (count <= 0) return 0f
        val cell = rowWidthPx / count
        val outer = TrackInset.roundToPx() + (if (count == 1) TrackInset else HalfGap).roundToPx()
        val inner = CapsulePadding.roundToPx() * 2
        (cell - outer - inner).coerceAtLeast(0).toFloat()
    }

    /**
     * 整行的字号（像素）。[longestRunsPx] 是各个标签按 [basePx] 排时最长不可断段的宽度。
     *
     * 都放得下时就是 [basePx]。否则在缩到 [minPx] 能放下的那些标签里按最紧的那个求比例（文字区少算 [MARGIN_PX]），
     * 乘上 [basePx] 后向下取到「[minPx] + 整数个 [stepPx]」那一档（和自动缩小的分档一样），不低于 [minPx]
     * （[basePx] 更小时以它为准）。
     *
     * 缩到 [minPx] 也放不下的标签不参与：缩小救不了它，照样在字母中间断开，整行不该为它变小，否则同一行里本来
     * 放得下的几格白白缩小。没有别的标签要缩时就是 [basePx]。
     */
    fun fontSizePx(longestRunsPx: List<Float>, textWidthPx: Float, basePx: Float, minPx: Float, stepPx: Float): Float {
        val lowest = min(minPx, basePx)
        val room = (textWidthPx - MARGIN_PX).coerceAtLeast(0f)
        var target = basePx
        for (longest in longestRunsPx) {
            if (longest <= textWidthPx) continue
            val ratio = basePx * room / longest
            if (ratio >= lowest) target = min(target, ratio)
        }
        if (target >= basePx) return basePx
        if (stepPx <= 0f) return target
        return (lowest + floor((target - lowest) / stepPx) * stepPx).coerceAtMost(basePx)
    }
}

@Preview(name = "控件", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "控件 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ControlsPreview() {
    ToolboxTheme(reducedMotion = true) {
        var iso by remember { mutableIntStateOf(0) }
        var f by remember { mutableFloatStateOf(4f) }
        var sw by remember { mutableIntStateOf(0) }
        var format by remember { mutableIntStateOf(0) }
        var band by remember { mutableIntStateOf(0) }
        var ending by remember { mutableIntStateOf(3) }
        val columns = listOf("服务状态", "制式", "数据卡卡槽", "LTE RSRP", "LTE RSRQ", "LTE RSSNR", "5G SS-RSRP")
        var column by remember { mutableIntStateOf(columns.lastIndex) }
        val light = ToolboxTheme.categories.light
        val palette = listOf(
            Color(0xFFFFFFFF), Color(0xFFFF3B30), Color(0xFF34C759), Color(0xFF0A84FF), Color(0xFFFFD60A), Color(0xFFFF9F0A),
            Color(0xFFBF5AF2), Color(0xFF64D2FF), Color(0xFF8E8E93), Color(0xFF1C1C1E), Color(0xFFFFB3C1), Color(0xFFA2845E),
        )
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ControlCard(title = "ISO") { OptionGroup(listOf("100", "200", "400", "800"), iso, { iso = it }) }
            // 长词、带单位、带「+」的标签：大字体下整行一起缩小，不在字母中间断开
            ControlCard(title = "格式") { OptionGroup(listOf("iBeacon", "Eddystone", "自定义"), format, { format = it }) }
            ControlCard(title = "频段") { OptionGroup(listOf("2.4\u00A0GHz", "5\u00A0GHz", "6\u00A0GHz"), band, { band = it }) }
            ControlCard(title = "行尾") { OptionGroup(listOf("无", "CR", "LF", "CR+LF"), ending, { ending = it }) }
            ControlCard(title = "列（放得下）") { ScrollingOptionGroup(listOf("电压", "电流", "功率", "温度"), iso, { iso = it }) }
            ControlCard(title = "列（要滚动）") { ScrollingOptionGroup(columns, iso, { iso = it }) }
            // 初始选中最后一项：一打开就滚到它，左边渐隐
            ControlCard(title = "列（选中最后一项）") { ScrollingOptionGroup(columns, column, { column = it }) }
            ControlCard { StepperRow("%.1f".format(f), "光圈 f 值", { f = (f - 1).coerceAtLeast(1f) }, { f += 1 }, canDecrement = f > 1f) }
            ControlCard(title = "预设") { SwatchPicker(palette, sw, { sw = it }, palette.indices.map { "颜色 $it" }) }
            InstrumentPanel(light.container) {
                StepperRow(
                    "12.0", "Hz · 720 次/分", {}, {},
                    valueStyle = ToolboxTheme.typography.readingStepperLarge,
                    captionColor = light.onContainerSecondary,
                )
            }
        }
    }
}

// 点一下中间的数值直接输入：平时、刚点开（旧值变淡）、正在输入（浅底只包数字，单位在外面，两边按钮变灰）
@Preview(name = "步进器 · 直接输入", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun StepperEntryPreview() {
    ToolboxTheme(reducedMotion = true) {
        val level = NumberEntry.of("-12", min = -36.0, max = 0.0, maxLength = 2)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ControlCard(title = "电平") {
                StepperRow(value = "−12 dB", caption = null, onDecrement = {}, onIncrement = {}, onValueClick = {})
            }
            ControlCard(title = "电平") {
                StepperRow(value = "−12 dB", caption = null, onDecrement = {}, onIncrement = {}, entry = level, entryUnit = "dB", onValueClick = {})
            }
            ControlCard(title = "电平") {
                StepperRow(
                    value = "−12 dB",
                    caption = null,
                    onDecrement = {},
                    onIncrement = {},
                    entry = level.digit(2),
                    entryUnit = "dB",
                    onValueClick = {},
                )
            }
        }
    }
}
