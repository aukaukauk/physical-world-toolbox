package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.LocalToolboxHaptics
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 底部导航的一项：文字从 strings.xml 取，图标用 [ToolboxIcons.NavTools] 这类。 */
@Immutable
data class BottomNavItem(val label: String, val icon: ImageVector)

/**
 * 底部导航栏（v2 首页 HomeD）：浮在内容上方的白色胶囊条（四周带一圈淡阴影），离屏幕左右和底边各 20，高 68、圆角 34、内边距 6；
 * 每项平分宽度，选中的一项是深底白字（圆角 28），其余透明底深字。图标 20 dp + 文字 14 / 800，间距 8。
 *
 * - 自己避让手势导航条（navigation bars insets），放在铺满整屏的 Box 底部即可：
 *   `Box(Modifier.fillMaxSize()) { 内容; BottomNavBar(…, Modifier.align(Alignment.BottomCenter)) }`。
 * - 内容要能滚到导航栏上方：可滚动内容的底部留 [ToolboxDimens.BottomNavClearance]（另加手势条高度，
 *   用了 safeDrawing 的页面已经加过了）。
 * - 读屏：整条是一组单选（selectableGroup），每项是 Tab 角色并报告选中状态。
 * - 大字体下每项随文字长高。只要有一项的文字放不下图标旁边，整条栏一起换成文字在图标下面（[IconLabel]、[NavLabelLayout]），
 *   不会出现中间一项竖排、两边横排。
 *
 * 在栏上左右拖，胶囊跟着手指走，甩一下能飞过一格，松手才换页（[segmentDrag]）。
 *
 * @param onSelect 点了某一项，或者把胶囊拖到了另一项松手；点已选中的项也会回调（页面可以用来滚回顶部）。
 */
@Composable
fun BottomNavBar(
    items: List<BottomNavItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val paneTitle = stringResource(R.string.ui_main_navigation)
    // 换了页签才振；点已选中的（页面用来滚回顶部）不振
    val selectionHaptic = rememberSelectionHaptic(selectedIndex, "BottomNavBar")
    val shape = ToolboxTheme.shapes.pill
    val haptics by rememberUpdatedState(LocalToolboxHaptics.current)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val indicator = rememberSegmentIndicator(selectedIndex, items.size)
    val spans = remember { SegmentSpans() }
    spans.ensureCount(items.size)
    // 横排还是竖排整条栏一起定：按最宽的那项文字判断。在组合阶段量，字体倍数、字体变了就重量
    val labelStyle = ToolboxTheme.typography.navLabel
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val labels = items.map { it.label }
    val widestLabelPx = remember(labels, labelStyle, density, fontFamilyResolver) {
        labels.maxOfOrNull {
            measurer.measure(it, labelStyle, softWrap = false, maxLines = 1, density = density, fontFamilyResolver = fontFamilyResolver).size.width
        } ?: 0
    }
    val count = items.size
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = ToolboxDimens.ScreenPadding, end = ToolboxDimens.ScreenPadding, bottom = 20.dp)
            .heightIn(min = ToolboxDimens.BottomNavHeight)
            .height(IntrinsicSize.Min)
            // 和工具页底部的浮动按钮同一圈淡阴影：白色胶囊压在白色列表行上时也看得出是浮着的
            .floatingHalo(ToolboxTheme.shapes.pill, colors.ink)
            .background(colors.card, ToolboxTheme.shapes.pill)
            .padding(6.dp)
            // Row 按权重分宽时，除不尽的一两个像素加给前面几项，各项会差 1 px；每项按自己的宽度判断横排还是竖排，
            // 差这 1 px 就可能结论不同，固有高度（按平分的宽度算）和实际排法也可能对不上。把交给 Row 的宽度收到正好能平分
            // （最多少「项数 − 1」个像素，居中放），各项一样宽，结论也就一样。
            // 放在 drawBehind 前面：选中块按各项在 Row 里的位置画，两者要在同一个坐标系里
            .layout { measurable, constraints ->
                val spare = if (constraints.hasBoundedWidth) {
                    NavLabelLayout.evenSpare(constraints.maxWidth, NavItemGap.roundToPx(), count)
                } else {
                    0
                }
                val placeable = measurable.measure(
                    constraints.copy(
                        minWidth = (constraints.minWidth - spare).coerceAtLeast(0),
                        maxWidth = constraints.maxWidth - spare,
                    ),
                )
                val width = (placeable.width + spare).coerceIn(constraints.minWidth, constraints.maxWidth)
                layout(width, placeable.height) { placeable.placeRelative(spare / 2, 0) }
            }
            // 选中的深色胶囊在各项下面滑动（和分段切换同一套），位置在绘制阶段读
            .drawBehind { drawSegmentIndicator(indicator, spans, colors.inkFill, shape) }
            .segmentDrag(
                state = indicator,
                spans = spans,
                disabled = { emptySet() },
                onHover = { haptics.perform(HapticKind.SELECTION, "BottomNavBar.drag") },
                onSettle = { target, lastHover ->
                    if (target != lastHover) haptics.perform(HapticKind.SELECTION, "BottomNavBar.drag")
                    // 拖动已经振过了，换页时不再振一次
                    selectionHaptic.forget()
                    if (target != indicator.selected) currentOnSelect(target)
                },
            )
            .semantics { this.paneTitle = paneTitle }
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(NavItemGap),
    ) {
        items.forEachIndexed { index, item ->
            NavItem(
                item = item,
                index = index,
                widestLabelPx = widestLabelPx,
                selected = index == selectedIndex,
                indicator = indicator,
                spans = spans,
                onClick = {
                    selectionHaptic.noteTap(index, selectedIndex)
                    onSelect(index)
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun NavItem(
    item: BottomNavItem,
    index: Int,
    widestLabelPx: Int,
    selected: Boolean,
    indicator: SegmentIndicatorState,
    spans: SegmentSpans,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val colors = ToolboxTheme.colors
    val interaction = remember { MutableInteractionSource() }
    LaunchedEffect(interaction, index) { interaction.interactions.collect { indicator.onInteraction(index, it) } }
    // 图标和文字的颜色跟着选中块盖住这一项的比例变（滑过来时逐渐变白），在绘制阶段求值
    val fg = remember(indicator, index, colors.ink, colors.onInk) { indicator.contentColor(index, { colors.ink }, colors.onInk) }
    val painter = rememberVectorPainter(item.icon)
    val still = remember(indicator, index) { { indicator.selected == index } }
    Box(
        modifier = modifier
            .heightIn(min = 56.dp)
            .selectable(
                selected = selected,
                role = Role.Tab,
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .pressScale(interaction, still)
            // 整项的矩形，选中块按它走
            .onPlaced { spans.record(index, it) }
            .padding(horizontal = 6.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        IconLabel(gap = 8.dp, widestLabelPx = widestLabelPx) {
            // 和 Icon(tint = …) 画法一样（SrcIn 着色），只是颜色在绘制阶段取
            Box(
                Modifier
                    .size(20.dp)
                    .drawBehind { with(painter) { draw(size, colorFilter = ColorFilter.tint(fg())) } },
            )
            BasicText(item.label, style = ToolboxTheme.typography.navLabel.copy(textAlign = TextAlign.Center), color = fg)
        }
    }
}

/**
 * 图标 + 文字：放得下就并排，放不下就文字换到图标下面。
 *
 * 放不放得下按 [widestLabelPx]（整条栏里最宽的那项文字）和本项文字里较宽的算，不只看本项：
 * 各项一样宽，所以整条栏的结论一样，要么都并排、要么都竖排（[NavLabelLayout.inline]）。
 *
 * 不用 FlowRow：导航栏靠 `IntrinsicSize.Min` 让三项等高，FlowRow 的固有高度不算换行，大字体下换行的文字会被裁掉。
 * 这里按同样的规则自己算固有高度。也不用 BoxWithConstraints 拿栏宽：子项里放 SubcomposeLayout，固有尺寸查询会崩溃。
 */
@Composable
private fun IconLabel(gap: Dp, widestLabelPx: Int, content: @Composable () -> Unit) {
    val policy = remember(gap, widestLabelPx) {
        object : MeasurePolicy {
            override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
                val (iconM, labelM) = measurables
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val icon = iconM.measure(loose)
                val gapPx = gap.roundToPx()
                val ownLabelPx = labelM.maxIntrinsicWidth(Constraints.Infinity)
                val inline = NavLabelLayout.inline(icon.width, gapPx, widestLabelPx, ownLabelPx, constraints.maxWidth)
                val label = labelM.measure(
                    if (inline) loose.copy(maxWidth = (constraints.maxWidth - icon.width - gapPx).coerceAtLeast(0)) else loose,
                )
                val w = if (inline) icon.width + gapPx + label.width else maxOf(icon.width, label.width)
                val h = if (inline) maxOf(icon.height, label.height) else icon.height + gapPx / 4 + label.height
                val width = w.coerceIn(constraints.minWidth, constraints.maxWidth)
                val height = h.coerceIn(constraints.minHeight, constraints.maxHeight)
                return layout(width, height) {
                    if (inline) {
                        val x = (width - w) / 2
                        icon.placeRelative(x, (height - icon.height) / 2)
                        label.placeRelative(x + icon.width + gapPx, (height - label.height) / 2)
                    } else {
                        val y = (height - h) / 2
                        icon.placeRelative((width - icon.width) / 2, y)
                        label.placeRelative((width - label.width) / 2, y + icon.height + gapPx / 4)
                    }
                }
            }

            private fun IntrinsicMeasureScope.heightFor(measurables: List<IntrinsicMeasurable>, width: Int): Int {
                val (iconM, labelM) = measurables
                val gapPx = gap.roundToPx()
                val iconW = iconM.maxIntrinsicWidth(Constraints.Infinity)
                val iconH = iconM.minIntrinsicHeight(iconW)
                val ownLabelPx = labelM.maxIntrinsicWidth(Constraints.Infinity)
                return if (NavLabelLayout.inline(iconW, gapPx, widestLabelPx, ownLabelPx, width)) {
                    maxOf(iconH, labelM.minIntrinsicHeight(width - iconW - gapPx))
                } else {
                    iconH + gapPx / 4 + labelM.minIntrinsicHeight(width)
                }
            }

            override fun IntrinsicMeasureScope.minIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
                heightFor(measurables, width)

            override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int) =
                heightFor(measurables, width)

            override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int) =
                measurables.maxOf { it.minIntrinsicWidth(height) }

            override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int {
                val (iconM, labelM) = measurables
                return iconM.maxIntrinsicWidth(height) + gap.roundToPx() + labelM.maxIntrinsicWidth(height)
            }
        }
    }
    Layout(content = content, measurePolicy = policy)
}

@Preview(name = "底部导航栏", widthDp = 390, heightDp = 200, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "底部导航栏 · 窄屏大字", widthDp = 360, heightDp = 260, fontScale = 1.6f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun BottomNavBarPreview() {
    ToolboxTheme(reducedMotion = true) {
        var selected by remember { mutableIntStateOf(0) }
        Box(Modifier.fillMaxSize()) {
            BottomNavBar(
                items = listOf(
                    BottomNavItem("工具", ToolboxIcons.NavTools),
                    BottomNavItem("数据源", ToolboxIcons.NavSources),
                    BottomNavItem("记录", ToolboxIcons.NavRecords),
                ),
                selectedIndex = selected,
                onSelect = { selected = it },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/** 导航栏各项之间的间距。 */
private val NavItemGap = 4.dp

/** 导航栏横排 / 竖排的判断，纯函数，单元测试直接测。 */
internal object NavLabelLayout {
    /**
     * 图标、间距和最宽的文字并排放得下（恰好等于也算）就横排。[widestLabelPx] 传整条栏最宽的文字，
     * 各项宽度 [maxWidthPx] 又一样，所以各项的结论一样。
     */
    fun inline(iconPx: Int, gapPx: Int, widestLabelPx: Int, maxWidthPx: Int): Boolean =
        iconPx + gapPx + widestLabelPx <= maxWidthPx

    /**
     * 某一项横排还是竖排：按整条栏最宽的文字 [widestLabelPx] 判断，本项文字 [ownLabelPx] 再短，最宽的那项放不下也竖排，
     * 整条栏才会一起换。本项比传进来的最宽值还宽时（没量到、量得不准）以本项为准，放不下的文字不会被横排挤窄。
     * 测量和固有高度都用这一个，两边的结论一样。
     */
    fun inline(iconPx: Int, gapPx: Int, widestLabelPx: Int, ownLabelPx: Int, maxWidthPx: Int): Boolean =
        inline(iconPx, gapPx, maxOf(widestLabelPx, ownLabelPx), maxWidthPx)

    /**
     * [widthPx] 宽、[count] 项、项间距 [gapPx] 时，要让出多少像素各项才能一样宽：去掉间距后除以项数的余数。
     * 没有项或只有一项时不用让。
     */
    fun evenSpare(widthPx: Int, gapPx: Int, count: Int): Int {
        if (count <= 1) return 0
        val free = widthPx - gapPx * (count - 1)
        return if (free > 0) free % count else 0
    }
}
