package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.LocalToolboxHaptics
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 底部导航的一项：[label] 只给读屏念，从 strings.xml 取；图标用 [ToolboxIcons.NavTools] 这类。 */
@Immutable
data class BottomNavItem(val label: String, val icon: ImageVector)

/**
 * 底部导航栏：浮在内容上方的白色胶囊条（四周带一圈淡阴影），和页面上的卡片一样宽，离屏幕底边 20，高 68、圆角 34、内边距 6；
 * 各项平分宽度，只有图标（28 dp），选中的一项是深底白色，其余透明底深色。
 * 不写字：每页顶上就是大标题，英文名又长，和图标并排会把整条撑满。
 *
 * - 自己避让手势导航条（navigation bars insets），放在铺满整屏的 Box 底部即可：
 *   `Box(Modifier.fillMaxSize()) { 内容; BottomNavBar(…, Modifier.align(Alignment.BottomCenter)) }`。
 * - 内容要能滚到导航栏上方：可滚动内容的底部留 [ToolboxDimens.BottomNavClearance]（另加手势条高度，
 *   用了 safeDrawing 的页面已经加过了）。
 * - 读屏：整条是一组单选（selectableGroup），每项是 Tab 角色并报告选中状态。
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
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = ToolboxDimens.ScreenPadding, end = ToolboxDimens.ScreenPadding, bottom = 20.dp)
            .height(ToolboxDimens.BottomNavHeight)
            // 和工具页底部的浮动按钮同一圈淡阴影：白色胶囊压在白色列表行上时也看得出是浮着的
            .floatingHalo(ToolboxTheme.shapes.pill, colors.ink)
            .background(colors.card, ToolboxTheme.shapes.pill)
            .padding(6.dp)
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
    // 图标的颜色跟着选中块盖住这一项的比例变（滑过来时逐渐变白），在绘制阶段求值
    val fg = remember(indicator, index, colors.ink, colors.onInk) { indicator.contentColor(index, { colors.ink }, colors.onInk) }
    val painter = rememberVectorPainter(item.icon)
    val still = remember(indicator, index) { { indicator.selected == index } }
    Box(
        modifier = modifier
            .selectable(
                selected = selected,
                role = Role.Tab,
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .semantics { contentDescription = item.label }
            .pressScale(interaction, still)
            // 整项的矩形，选中块按它走
            .onPlaced { spans.record(index, it) },
        contentAlignment = Alignment.Center,
    ) {
        // 和 Icon(tint = …) 画法一样（SrcIn 着色），只是颜色在绘制阶段取
        Box(
            Modifier
                .size(28.dp)
                .drawBehind { with(painter) { draw(size, colorFilter = ColorFilter.tint(fg())) } },
        )
    }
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
