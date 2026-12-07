package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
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
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.sharedCard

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
 * - **实时读数**（[liveValue] 不为 null）：深色底、白色工具名，第二行是「318 lx · 实时」，用 [accentColor]
 *   （所属分类色，在 inkFill 上 ≥ 4.5:1）、13 / 700 等宽数字。v2 稿里每个分类只有已经实现的那一个工具是这样。
 * - **待做 / 本机不支持**（[status]）：v2 稿没有画，按同一套语言补的：浅灰（track）底、工具名和说明都用
 *   深色 / 次要文字色（不再整体半透明，v0.0.1 那种做法在半透明的白卡上次要文字只有约 2.6:1），
 *   工具名后面跟一个白底小标签写明状态，整张卡不可点。
 *
 * 大字体下卡片随文字长高；一排两张时放进 [TileGrid]，同一行等高。
 *
 * **横跨整行**（[wide]，一栏是单数时 [TileGrid] 把最后一张拉满整行）：不是把半宽的卡片拉长，而是换成横排，
 * 和首页最后一行的「设备本体」色块同一个思路：左边工具名，后面跟说明（硬件要求标签、说明文字），
 * 放不下时说明换到名字下面；右边是状态标签（「待做」）或深色卡的「318 lx · 实时」，垂直居中。
 * 最低 [WideTileMinHeight] 高，比两列的卡（70）矮一档，一眼看得出是这一栏的最后一张。
 *
 * @param liveValue 实时读数，例如 `{ "318 lx" }`。lambda：读数变化时只重组卡片里的那一行。
 *   组件会接上「 · 实时」。
 * @param statusLabel 待做 / 本机不支持时标签上的字（从 strings.xml 取，例如「待做」）。
 * @param wide 横跨整行的横排版式，一般直接传 [TileGridScope.isWide]。
 * @param onClick 只在 [ToolTileStatus.Available] 时生效。
 * @param sharedKey 点开的页面的路由：页面从这张卡片展开、关闭时收回来（[sharedCard]）。只在可点时生效。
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
    wide: Boolean = false,
    sharedKey: String? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val available = status == ToolTileStatus.Available
    val dark = available && liveValue != null
    val container = when {
        dark -> colors.inkFill
        available -> colors.card
        else -> colors.track
    }
    val base = (if (available) modifier.sharedCard(sharedKey, ToolboxTheme.shapes.card).pressable(onClick = onClick) else modifier.semantics(mergeDescendants = true) {})
        .clip(ToolboxTheme.shapes.card)
        .background(container)
    val nameText: @Composable () -> Unit = {
        Text(name, style = typography.cardTitle.headingLineBreak(), color = if (dark) colors.onInk else colors.ink)
    }
    // 说明那一行：硬件要求标签 + 说明文字。深色实时卡没有这一行
    val detail: (@Composable () -> Unit)? = if (!dark && (requirement != null || blurb.isNotEmpty())) {
        {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (requirement != null) Tag(requirement, compact = true)
                if (blurb.isNotEmpty()) Text(blurb, style = typography.label.headingLineBreak(), color = colors.inkSecondary)
            }
        }
    } else {
        null
    }
    if (wide) {
        Row(
            modifier = base
                .heightIn(min = WideTileMinHeight)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 名字和说明横排；放不下时说明换到名字下面
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                nameText()
                detail?.invoke()
            }
            when {
                dark -> LiveLine(liveValue, accentColor, Modifier.padding(start = 12.dp))
                !available && statusLabel != null -> StatusTag(statusLabel, Modifier.padding(start = 12.dp))
            }
        }
    } else {
        Column(
            modifier = base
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
                nameText()
                if (!available && statusLabel != null) StatusTag(statusLabel)
            }
            if (dark) LiveLine(liveValue, accentColor) else detail?.invoke()
        }
    }
}

/** 横跨整行的工具卡的最低高度：一行字加上下各 12 的内边距，比两列的卡（70）矮一档。 */
private val WideTileMinHeight = 58.dp

/** 单独的重组范围：实时读数变化时只重组这一行。 */
@Composable
private fun LiveLine(liveValue: () -> String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.ui_live_suffix, liveValue()),
        // 窄屏大字时换行，各行长度平均：不会把「实时」拆成两行
        style = ToolboxTheme.typography.numericLabel.copy(fontSize = ToolboxTheme.typography.sectionLabel.fontSize).headingLineBreak(),
        color = color,
        modifier = modifier,
    )
}

/** [TileGrid] 里一格内容所在的范围。 */
@Stable
sealed interface TileGridScope {
    /** 这一格横跨整行：[TileGrid] 的 `widenLast` 打开、最后一行只剩它一格。[ToolTile] 传 `wide = isWide`。 */
    val isWide: Boolean
}

private data object NormalCell : TileGridScope {
    override val isWide = false
}

private data object WideCell : TileGridScope {
    override val isWide = true
}

/**
 * 等宽等高的网格（分类页的两列工具卡）：一行 [columns] 格，格间距 [spacing]，同一行的高度取各格 **实际测量** 的最高值
 * （和 [ReadingCardRow] 一样，不靠固有高度，换行的文字不会被裁）。最后一行不满时右边留空。
 *
 * [widenLast]：最后一行只剩一格时（两列里放单数张卡），让它横跨整行，不在半行里孤零零地放一张。
 * 这一格的 [TileGridScope.isWide] 为 true，内容要换成横排的版式（[ToolTile] 的 `wide`），不要把竖排的卡片硬拉宽。
 * 分类页的工具卡打开它；数据源页的分量格这类数据格子不打开。
 *
 * ```
 * TileGrid(itemCount = cards.size, widenLast = true) { i ->
 *     ToolTile(…, wide = isWide)
 * }
 * ```
 *
 * @param item 第 i 格的内容，一般是一个 [ToolTile]。
 */
@Composable
fun TileGrid(
    itemCount: Int,
    modifier: Modifier = Modifier,
    columns: Int = 2,
    spacing: Dp = ToolboxDimens.TileGap,
    widenLast: Boolean = false,
    item: @Composable TileGridScope.(index: Int) -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
        (0 until itemCount).chunked(columns).forEach { row ->
            if (widenLast && columns > 1 && row.size == 1) {
                // 只可能是最后一行：前面的行都是满的
                EqualHeightRow(spacing = spacing, columns = 1) { WideCell.item(row.single()) }
            } else {
                EqualHeightRow(spacing = spacing, columns = columns) {
                    row.forEach { NormalCell.item(it) }
                }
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

@Preview(name = "工具卡 v2", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "工具卡 v2 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ToolTilePreview() {
    ToolboxTheme(reducedMotion = true) {
        val light = ToolboxTheme.categories.light
        val tiles: List<@Composable (wide: Boolean) -> Unit> = listOf(
            { ToolTile("测光表", "", {}, liveValue = { "318 lx" }, accentColor = light.container, wide = it) },
            { ToolTile("取色仪", "相机取色，HEX / RGB / HSL", {}, wide = it) },
            { ToolTile("AR 测量", "距离、面积", {}, requirement = "需 ARCore", wide = it) },
            { ToolTile("Wi-Fi RTT 测距", "", {}, requirement = "需 802.11mc", wide = it) },
            { ToolTile("频闪检测", "灯和屏幕的 PWM", {}, status = ToolTileStatus.Todo, statusLabel = "待做", wide = it) },
            { ToolTile("UWB 测距", "要对端设备", {}, status = ToolTileStatus.Unsupported, statusLabel = "本机不支持", wide = it) },
            { ToolTile("节拍器", "声音或振动", {}, status = ToolTileStatus.Todo, statusLabel = "待做", wide = it) },
        )
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(ToolboxDimens.TileGap)) {
            // 单数张：最后一张横跨整行
            TileGrid(tiles.size, widenLast = true) { tiles[it](isWide) }
            // 横排版式的另外几种：深色实时卡、可点的白卡、带硬件要求标签
            listOf(0, 1, 2).forEach { tiles[it](true) }
        }
    }
}
