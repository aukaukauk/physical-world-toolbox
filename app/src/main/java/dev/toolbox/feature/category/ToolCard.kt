package dev.toolbox.feature.category

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxTheme

/** 卡片变淡时的不透明度。 */
private const val DimmedAlpha = 0.5f

/**
 * 工具卡（原型 Category.dc.html 的 `.c`）：圆角 22，内边距 13 / 14，最低 72 高，上面工具名，下面一句说明。
 *
 * - 可用的工具：深色卡片，说明用工具所属分类的颜色，可点。
 * - 待做 / 本机不支持：白色卡片整体变淡，工具名后面跟一个浅灰标签，不可点。
 */
@Composable
fun ToolCard(card: ToolCardUi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val ready = card.clickable
    val tag = when (card.status) {
        ToolCardStatus.READY -> null
        ToolCardStatus.TODO -> stringResource(R.string.category_todo)
        ToolCardStatus.UNSUPPORTED -> stringResource(R.string.category_unsupported)
    }
    val base = if (ready) {
        modifier.pressable(onClick = onClick)
    } else {
        modifier
            .alpha(DimmedAlpha)
            .semantics(mergeDescendants = true) {}
    }
    Column(
        modifier = base
            .clip(ToolboxTheme.shapes.card)
            .background(if (ready) colors.ink else colors.card)
            .padding(horizontal = 14.dp, vertical = 13.dp)
            .heightIn(min = 72.dp - 26.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // 窄屏大字时标签换到下一行，不挤工具名
        FlowRow(
            modifier = Modifier.padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(card.tool.name),
                style = typography.cardTitle,
                color = if (ready) colors.onInk else colors.ink,
            )
            if (tag != null) StatusChip(tag, tone = ChipTone.Track)
        }
        Text(
            text = stringResource(card.tool.blurb),
            style = typography.label,
            color = if (ready) card.tool.category.color.container else colors.inkSecondary,
        )
    }
}

/** 两列工具卡，同一行等宽等高，卡片间距 8（原型 `gap: 8px`）。单数时最后一格留空。 */
@Composable
fun ToolCardGrid(
    cards: List<ToolCardUi>,
    onTool: (ToolId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cards.chunked(2).forEach { row ->
            EqualHeightRow(spacing = 8.dp, columns = 2) {
                row.forEach { card -> ToolCard(card, onClick = { onTool(card.tool.id) }) }
            }
        }
    }
}

/**
 * 等宽等高的一行，高度取各格 **实际测量** 的最高值。
 * 不用 [dev.toolbox.ui.components.ReadingCardRow]：它靠固有高度，卡片里的 FlowRow 报的固有高度偏小，
 * 换行后的说明会被裁掉。这里先按宽度量一遍真实高度，再按统一高度放置。
 *
 * @param columns 一行的格数；子项少于格数时右边留空（单数张卡片的最后一行）。
 */
@Composable
private fun EqualHeightRow(
    spacing: Dp,
    columns: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    SubcomposeLayout(modifier) { constraints ->
        val gap = spacing.roundToPx()
        val width = constraints.maxWidth
        val cell = ((width - gap * (columns - 1)) / columns).coerceAtLeast(0)
        val height = subcompose("measure", content)
            .maxOfOrNull { it.measure(Constraints(minWidth = cell, maxWidth = cell)).height } ?: 0
        val placeables = subcompose("place", content).map { it.measure(Constraints.fixed(cell, height)) }
        layout(width, height) {
            placeables.forEachIndexed { i, p -> p.placeRelative(i * (cell + gap), 0) }
        }
    }
}

@Preview(name = "工具卡", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun ToolCardPreview() {
    ToolboxTheme(reducedMotion = true) {
        ToolCardGrid(
            cards = listOf(
                ToolCardUi(ToolCatalog[ToolId.SOUND_LEVEL], ToolCardStatus.READY),
                ToolCardUi(ToolCatalog[ToolId.PITCH], ToolCardStatus.TODO),
                ToolCardUi(ToolCatalog[ToolId.REVERB_RT60], ToolCardStatus.UNSUPPORTED),
            ),
            onTool = {},
            modifier = Modifier.padding(20.dp),
        )
    }
}
