package dev.toolbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.LocalToolboxHaptics
import dev.toolbox.ui.haptics.SelectionHaptic
import dev.toolbox.ui.haptics.rememberChangeHaptic
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.addSmoothRoundRect
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 工具页的白色控件卡（v2 稿 ToolExposure / ToolStrobe / ToolColorGen）：圆角 28、内边距 16、块间距 10。
 * [title] 是左上角的 15 / 800 标题（「ISO」「光源」「预设」），[trailing] 放在标题右边（例如当前值）。
 * 里面放 [OptionGroup]、[SwatchPicker]、[StepperRow] 等。
 */
@Composable
fun ControlCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.card)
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
 * 步进器一行（v2 稿曝光计算的光圈、频闪仪的频率、颜色发生器的亮度）：`−  数值 / 说明  +`。
 * 两边是 56 dp 的深色圆按钮，中间数值（默认 44 sp，放不下自动缩小）和说明（13 / 700）。
 *
 * - **长按连续增减**：按下立即走一步，按住 0.4 s 后开始连续走，越按越快（间隔 100 ms 逐步缩到 30 ms）。
 *   页面只管在回调里加减并夹到范围内；到头时把 [canDecrement] / [canIncrement] 设为 false，按钮变灰、连发停止。
 * - 读屏：两个按钮是「减小」「增大」（可改），中间的数值和说明合成一句，变化时自动播报（liveRegion）。
 * - 放在白卡片里用默认颜色；放在分类色主读数区里（频闪仪）时把 [valueStyle] 换成
 *   [dev.toolbox.ui.theme.ToolboxTypography.readingStepperLarge]、[captionColor] 换成分类的 `onContainerSecondary`。
 */
@Composable
fun StepperRow(
    value: String,
    caption: String,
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
) {
    // 每走一格（显示的值真的变了）一下；到头了值不变就不振。长按连发时由触感入口限到最密 50 ms 一下
    val stepHaptic = rememberChangeHaptic(value, HapticKind.STEP, "StepperRow")
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton(ToolboxIcons.Minus, decrementContentDescription, canDecrement) {
            stepHaptic.noteAction()
            onDecrement()
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            NumericText(value, style = valueStyle, color = valueColor, textAlign = TextAlign.Center)
            Text(caption, style = ToolboxTheme.typography.sectionLabel, color = captionColor, textAlign = TextAlign.Center)
        }
        StepButton(ToolboxIcons.Plus, incrementContentDescription, canIncrement) {
            stepHaptic.noteAction()
            onIncrement()
        }
    }
}

/** 长按连发：按住多久开始连发、起始间隔、最短间隔。 */
private const val RepeatDelayMillis = 400L
private const val RepeatStartMillis = 100L
private const val RepeatFastestMillis = 30L

@Composable
private fun StepButton(icon: ImageVector, contentDescription: String, enabled: Boolean, onStep: () -> Unit) {
    val colors = ToolboxTheme.colors
    val step by rememberUpdatedState(onStep)
    val isEnabled by rememberUpdatedState(enabled)
    val interaction = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val bg by animateColorAsState(if (enabled) colors.inkFill else colors.track, ToolboxTheme.motion.controlColor(), label = "step-bg")
    // 图标和底色一起渐变，不要底色在变、图标先跳
    val fg by animateColorAsState(if (enabled) colors.onInk else colors.inkSecondary, ToolboxTheme.motion.controlColor(), label = "step-fg")
    Box(
        modifier = Modifier
            .size(56.dp)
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
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(26.dp))
    }
}

/**
 * 选项组（v2 稿曝光计算的 ISO、频闪仪的光源）：浅灰底槽里一排等宽小胶囊，单选，选中的深底白字。
 *
 * 和 [SegmentedToggle] 是同一个组件的两种用法，画法共用：
 * - [SegmentedToggle]：切换整块视图（工具 / 数据源、磁北 / 真北），读屏角色是 Tab，字 15 / 700。
 * - [OptionGroup]：选一个参数值，读屏角色是单选按钮，字 14 / 700。
 * 原型的胶囊高 38，这里和分段切换一样做 40（每格可点区域 48，底槽内边距 4）。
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
 * 选项多、一排等宽格子装不下时用的选项组（记录详情页切换看哪一列）：画法和 [OptionGroup] 一样，
 * 但每格按文字的宽度、文字不折行，一排放不下就横向滚动；放得下时把多出来的宽度平分给各格，铺满底槽。
 * 选中的格子不在可见范围里时滚到看得见。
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
    LaunchedEffect(selectedIndex) {
        // 第一次组合时还没排版（边界是空的）：不动，滚动位置由 rememberScrollState 自己恢复
        val start = edges.start(selectedIndex) ?: return@LaunchedEffect
        val end = edges.end(selectedIndex) ?: return@LaunchedEffect
        val viewport = edges.total - scroll.maxValue
        val target = when {
            start < scroll.value -> start
            end > scroll.value + viewport -> end - viewport
            else -> return@LaunchedEffect
        }
        if (motion.reduced) scroll.scrollTo(target) else scroll.animateScrollTo(target)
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
                        .pressScale(interaction)
                        .clip(shape)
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

/** [ScrollingOptionGroup] 各格的左右边界（像素，从这一排的起点算）。排版时写，滚动时读，都在主线程。 */
private class CellEdges {
    private var ends = IntArray(0)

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
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val shape = ToolboxTheme.shapes.pill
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
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.track)
            // 选中块画在底槽上、各格文字下面，位置在绘制阶段读
            .drawBehind { drawSegmentIndicator(indicator, spans, colors.inkFill, shape) }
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
            .height(IntrinsicSize.Min)
            .selectableGroup(),
    ) {
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val enabled = index !in disabledIndices
            val interaction = remember { MutableInteractionSource() }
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
                        start = if (index == 0) 4.dp else 2.dp,
                        end = if (index == labels.lastIndex) 4.dp else 2.dp,
                        top = 4.dp,
                        bottom = 4.dp,
                    )
                    // 胶囊的矩形，选中块按它走
                    .onPlaced { spans.record(index, it) }
                    .pressScale(interaction)
                    .clip(shape)
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(text = label, style = textStyle.copy(textAlign = TextAlign.Center), color = fg)
            }
        }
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
        val light = ToolboxTheme.categories.light
        val palette = listOf(
            Color(0xFFFFFFFF), Color(0xFFFF3B30), Color(0xFF34C759), Color(0xFF0A84FF), Color(0xFFFFD60A), Color(0xFFFF9F0A),
            Color(0xFFBF5AF2), Color(0xFF64D2FF), Color(0xFF8E8E93), Color(0xFF1C1C1E), Color(0xFFFFB3C1), Color(0xFFA2845E),
        )
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ControlCard(title = "ISO") { OptionGroup(listOf("100", "200", "400", "800"), iso, { iso = it }) }
            ControlCard(title = "列（放得下）") { ScrollingOptionGroup(listOf("电压", "电流", "功率", "温度"), iso, { iso = it }) }
            ControlCard(title = "列（要滚动）") {
                ScrollingOptionGroup(
                    listOf("服务状态", "制式", "数据卡卡槽", "LTE RSRP", "LTE RSRQ", "LTE RSSNR", "5G SS-RSRP"),
                    iso,
                    { iso = it },
                )
            }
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
