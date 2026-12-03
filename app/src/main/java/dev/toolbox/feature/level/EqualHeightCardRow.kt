package dev.toolbox.feature.level

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import dev.toolbox.ui.theme.ToolboxDimens

/**
 * 和 `ReadingCardRow` 一样：一排等宽、等高的卡片，间距 10。水平仪、测光表、指南针共用。
 *
 * 临时替代：`ReadingCardRow` 用 `Constraints.fixed` 量每一格，而 `NumericText` 收紧行高时把这个高度上限
 * 原样交给自动缩小，自动缩小按字体自带行距（约 1.27 em）判断「放不下」于是缩小；缩小后固有高度变小，
 * 下一次布局给的高度更小……读数一变就一路缩到最小字号。这里只给最小高度、不限最大高度，
 * 自动缩小只看宽度。`NumericText` 修好后换回 `ReadingCardRow`，删掉这个文件。
 */
@Composable
internal fun EqualHeightCardRow(
    modifier: Modifier = Modifier,
    spacing: Dp = ToolboxDimens.GridGap,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        if (measurables.isEmpty()) return@Layout layout(0, 0) {}
        val gap = spacing.roundToPx()
        val totalWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val cellWidth = ((totalWidth - gap * (measurables.size - 1)) / measurables.size).coerceAtLeast(0)
        val minHeight = measurables.maxOf { it.maxIntrinsicHeight(cellWidth) }
        val placeables = measurables.map {
            it.measure(Constraints(minWidth = cellWidth, maxWidth = cellWidth, minHeight = minHeight))
        }
        val height = placeables.maxOf { it.height }
        layout(totalWidth, height) {
            var x = 0
            placeables.forEach {
                it.placeRelative(x, 0)
                x += cellWidth + gap
            }
        }
    }
}
