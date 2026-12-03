package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.LocalReducedMotion
import dev.toolbox.ui.theme.LocalToolboxMotion
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme

/** 分类页工具卡的状态。和目录里的「实现了没有」「本机支持不支持」对应，由页面换算。 */
enum class ToolTileStatus {
    /** 可用：白卡片（有实时读数时是深色卡片），可点。 */
    Available,

    /** 还没做：浅灰卡片，带「待做」标签，不可点。 */
    Todo,

    /** 本机缺硬件：浅灰卡片，带「本机不支持」标签，不可点。 */
    Unsupported,
}

/**
 * 分类页的工具卡（v2 稿 Cat*.dc.html 的 `.c`）：圆角 22、内边距 12 / 14、最低 70 高，上面工具名（16 / 800），
 * 下面一行说明（12 / 600）。
 *
 * - **普通**：白底，说明是次要文字色；说明前面可以带一个小号硬件要求标签 [requirement]（「需 ARCore」）。
 * - **实时读数**（[liveValue] 不为 null）：深色底、白色工具名，第二行是「318 lux · 实时」，用 [accentColor]
 *   （所属分类色，在 ink 上 ≥ 7.7:1）、13 / 700 等宽数字。v2 稿里每个分类只有已经实现的那一个工具是这样。
 * - **待做 / 本机不支持**（[status]）：v2 稿没有画，按同一套语言补的：浅灰（track）底、工具名和说明都用
 *   深色 / 次要文字色（不再整体半透明，v0.0.1 那种做法在半透明的白卡上次要文字只有约 2.6:1），
 *   工具名后面跟一个白底小标签写明状态，整张卡不可点。
 *
 * 大字体下卡片随文字长高；一排两张时放进 [TileGrid]，同一行等高。
 *
 * @param liveValue 实时读数，例如 `{ "318 lux" }`。lambda：读数变化时只重组卡片里的那一行。
 *   组件会接上「 · 实时」。
 * @param statusLabel 待做 / 本机不支持时标签上的字（从 strings.xml 取，例如「待做」）。
 * @param onClick 只在 [ToolTileStatus.Available] 时生效。
 */
@Composable
fun ToolTile(
    name: String,
    blurb: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    status: ToolTileStatus = ToolTileStatus.Available,
    statusLabel: String? = null,
    requirement: String? = null,
    liveValue: (() -> String)? = null,
    accentColor: Color = ToolboxTheme.colors.onInkSecondary,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val available = status == ToolTileStatus.Available
    val dark = available && liveValue != null
    val container = when {
        dark -> colors.ink
        available -> colors.card
        else -> colors.track
    }
    val base = if (available) modifier.pressable(onClick = onClick) else modifier.semantics(mergeDescendants = true) {}
    Column(
        modifier = base
            .clip(ToolboxTheme.shapes.card)
            .background(container)
            .heightIn(min = 70.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        FlowRow(
            modifier = Modifier.padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, style = typography.cardTitle, color = if (dark) colors.onInk else colors.ink)
            if (!available && statusLabel != null) {
                Text(
                    statusLabel,
                    style = typography.tag,
                    color = colors.ink,
                    modifier = Modifier
                        .clip(ToolboxTheme.shapes.pill)
                        .background(colors.card)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        if (dark) {
            LiveLine(liveValue, accentColor)
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (requirement != null) Tag(requirement, compact = true)
                if (blurb.isNotEmpty()) Text(blurb, style = typography.label, color = colors.inkSecondary)
            }
        }
    }
}

/** 单独的重组范围：实时读数变化时只重组这一行。 */
@Composable
private fun LiveLine(liveValue: () -> String, color: Color) {
    Text(
        text = stringResource(R.string.ui_live_suffix, liveValue()),
        style = ToolboxTheme.typography.numericLabel.copy(fontSize = ToolboxTheme.typography.sectionLabel.fontSize),
        color = color,
    )
}

/**
 * 等宽等高的网格（分类页的两列工具卡）：一行 [columns] 格，格间距 [spacing]，同一行的高度取各格 **实际测量** 的最高值
 * （和 [ReadingCardRow] 一样，不靠固有高度，换行的文字不会被裁）。最后一行不满时右边留空。
 *
 * @param item 第 i 格的内容，一般是一个 [ToolTile]。
 */
@Composable
fun TileGrid(
    itemCount: Int,
    modifier: Modifier = Modifier,
    columns: Int = 2,
    spacing: Dp = ToolboxDimens.TileGap,
    item: @Composable (index: Int) -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
        (0 until itemCount).chunked(columns).forEach { row ->
            EqualHeightRow(spacing = spacing, columns = columns) {
                row.forEach { item(it) }
            }
        }
    }
}

@Composable
private fun EqualHeightRow(spacing: Dp, columns: Int, content: @Composable () -> Unit) {
    SubcomposeLayout { constraints ->
        val gap = spacing.roundToPx()
        val width = constraints.maxWidth
        val cell = ((width - gap * (columns - 1)) / columns).coerceAtLeast(0)
        val height = subcompose(GridSlot.Measure) {
            // 只量高度的那份：关掉动画，看不见的副本不白跑
            CompositionLocalProvider(
                LocalReducedMotion provides true,
                LocalToolboxMotion provides ToolboxMotion(reduced = true),
                content = content,
            )
        }.maxOfOrNull { it.measure(Constraints(minWidth = cell, maxWidth = cell)).height } ?: 0
        val placeables = subcompose(GridSlot.Place, content).map { it.measure(Constraints.fixed(cell, height)) }
        layout(width, height) {
            placeables.forEachIndexed { i, p -> p.placeRelative(i * (cell + gap), 0) }
        }
    }
}

private enum class GridSlot { Measure, Place }

@Preview(name = "工具卡 v2", widthDp = 390, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Preview(name = "工具卡 v2 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun ToolTilePreview() {
    ToolboxTheme(reducedMotion = true) {
        val light = ToolboxTheme.categories.light
        val tiles: List<@Composable () -> Unit> = listOf(
            { ToolTile("测光表", "", {}, liveValue = { "318 lux" }, accentColor = light.container) },
            { ToolTile("色彩侦测", "取色，RGB / HEX", {}) },
            { ToolTile("AR 测量", "距离、面积", {}, requirement = "需 ARCore") },
            { ToolTile("Wi-Fi RTT 测距", "", {}, requirement = "需路由器支持 802.11mc") },
            { ToolTile("频闪检测", "灯和屏幕的 PWM", {}, status = ToolTileStatus.Todo, statusLabel = "待做") },
            { ToolTile("UWB 测距", "要对端设备", {}, status = ToolTileStatus.Unsupported, statusLabel = "本机不支持") },
            { ToolTile("放大镜", "变焦加补光", {}) },
        )
        TileGrid(tiles.size, Modifier.padding(20.dp)) { tiles[it]() }
    }
}
