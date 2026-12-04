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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 底部导航的一项：文字从 strings.xml 取，图标用 [ToolboxIcons.NavTools] 这类。 */
@Immutable
data class BottomNavItem(val label: String, val icon: ImageVector)

/**
 * 底部导航栏（v2 首页 HomeD）：浮在内容上方的白色胶囊条（带一层淡阴影），离屏幕左右和底边各 20，高 68、圆角 34、内边距 6；
 * 每项平分宽度，选中的一项是深底白字（圆角 28），其余透明底深字。图标 20 dp + 文字 14 / 800，间距 8。
 *
 * - 自己避让手势导航条（navigation bars insets），放在铺满整屏的 Box 底部即可：
 *   `Box(Modifier.fillMaxSize()) { 内容; BottomNavBar(…, Modifier.align(Alignment.BottomCenter)) }`。
 * - 内容要能滚到导航栏上方：可滚动内容的底部留 [ToolboxDimens.BottomNavClearance]（另加手势条高度，
 *   用了 safeDrawing 的页面已经加过了）。
 * - 读屏：整条是一组单选（selectableGroup），每项是 Tab 角色并报告选中状态。
 * - 大字体下每项随文字长高，文字放不下时换到图标下面（[IconLabel]）。
 *
 * @param onSelect 点了某一项；点已选中的项也会回调（页面可以用来滚回顶部）。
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
    val indicator = rememberSegmentIndicator(selectedIndex, items.size)
    val spans = remember { SegmentSpans() }
    spans.ensureCount(items.size)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = ToolboxDimens.ScreenPadding, end = ToolboxDimens.ScreenPadding, bottom = 20.dp)
            .heightIn(min = ToolboxDimens.BottomNavHeight)
            .height(IntrinsicSize.Min)
            // 和工具页底部的浮动按钮同一层淡阴影：白色胶囊压在白色列表行上时也看得出是浮着的
            .shadow(FloatingActionElevation, ToolboxTheme.shapes.pill, clip = false, ambientColor = colors.ink, spotColor = colors.ink)
            .clip(ToolboxTheme.shapes.pill)
            .background(colors.card)
            .padding(6.dp)
            // 选中的深色胶囊在各项下面滑动（和分段切换同一套，只滑不拖），位置在绘制阶段读
            .drawBehind { drawSegmentIndicator(indicator, spans, colors.ink, shape) }
            .semantics { this.paneTitle = paneTitle }
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEachIndexed { index, item ->
            NavItem(
                item = item,
                index = index,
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
            .pressScale(interaction)
            .clip(ToolboxTheme.shapes.pill)
            // 整项的矩形，选中块按它走
            .onPlaced { spans.record(index, it) }
            .padding(horizontal = 6.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        IconLabel(gap = 8.dp) {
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
 * 不用 FlowRow：导航栏靠 `IntrinsicSize.Min` 让三项等高，FlowRow 的固有高度不算换行，大字体下换行的文字会被裁掉。
 * 这里按同样的规则自己算固有高度。
 */
@Composable
private fun IconLabel(gap: Dp, content: @Composable () -> Unit) {
    val policy = remember(gap) {
        object : MeasurePolicy {
            override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
                val (iconM, labelM) = measurables
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val icon = iconM.measure(loose)
                val gapPx = gap.roundToPx()
                val inline = icon.width + gapPx + labelM.maxIntrinsicWidth(Constraints.Infinity) <= constraints.maxWidth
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
                return if (iconW + gapPx + labelM.maxIntrinsicWidth(Constraints.Infinity) <= width) {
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

@Preview(name = "底部导航栏", widthDp = 390, heightDp = 200, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Preview(name = "底部导航栏 · 窄屏大字", widthDp = 360, heightDp = 260, fontScale = 1.6f, backgroundColor = 0xFFF2F4F7, showBackground = true)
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
