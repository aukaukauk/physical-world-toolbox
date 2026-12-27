package dev.toolbox.feature.wifisignal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.addSmoothRoundRect

/**
 * 主读数区下半截的信道图：每个热点一块，横向是它占用的那段频率，高度按信号强弱；深色的是当前连接，写着信道号。
 * 换频段时旧的淡出、新的淡入；同一个频段里来了新结果直接换。
 */
@Composable
internal fun ChannelChart(state: WifiSignalUiState, modifier: Modifier = Modifier) {
    val empty = state.chart.isEmpty()
    val swap = rememberValueSwap(
        key = state.band to empty,
        value = Shown(state.chart, state.ticks, state.reading?.channel?.toString()),
        waiting = empty,
    )
    val shown = swap.shown
    val fade = Modifier.graphicsLayer { alpha = swap.alpha() }
    val inset = Modifier.padding(horizontal = ToolboxDimens.PanelPadding)
    Column(modifier.fillMaxWidth()) {
        ChannelBlocks(shown.blocks, shown.channel, inset, swap.alpha)
        ChannelTicks(shown.ticks, inset.then(fade).padding(top = 8.dp, bottom = 14.dp))
    }
}

private data class Shown(val blocks: List<ChannelBlock>, val ticks: List<ChannelTick>, val channel: String?)

/** @param alpha 各块的透明度，绘制时读；底下的基线一直在。 */
@Composable
private fun ChannelBlocks(blocks: List<ChannelBlock>, channel: String?, modifier: Modifier, alpha: () -> Float) {
    val colors = ToolboxTheme.colors
    val measurer = rememberTextMeasurer()
    val style = ToolboxTheme.typography.readingInline
    val label = remember(channel, style, measurer) { channel?.let { measurer.measure(it, style) } }
    // 各块的轮廓轮流写进同一条路径，重画时不再新建路径
    val path = remember { Path() }
    Canvas(modifier.fillMaxWidth().height(162.dp)) {
        val a = alpha()
        val line = 3.dp.toPx()
        val bottom = size.height - line / 2
        for (b in blocks) {
            val left = b.from * size.width
            val right = b.to * size.width
            if (right - left < 1f) continue
            val top = bottom - b.height * bottom
            val r = minOf(16.dp.toPx(), (right - left) / 2.4f, (bottom - top) / 2)
            path.rewind()
            path.addSmoothRoundRect(left, top, right, bottom, topLeft = r, topRight = r, bottomRight = 0f, bottomLeft = 0f)
            drawPath(path, if (b.current) colors.inkFill else colors.card, alpha = if (b.current) a else a * NEIGHBOR_ALPHA)
            // 块太窄、太矮时不写，下面「信道」一格里也有
            val margin = 9.dp.toPx()
            if (b.current && label != null && right - left > label.size.width + margin && bottom - top > label.size.height + 2 * margin) {
                drawText(label, colors.card, Offset((left + right - label.size.width) / 2, top + margin), a)
            }
        }
        drawLine(colors.ink, Offset(line / 2, bottom), Offset(size.width - line / 2, bottom), line, StrokeCap.Round)
    }
}

/** 别的热点画成半透明的白，叠在一起的地方更白，看得出挤。 */
private const val NEIGHBOR_ALPHA = 0.5f

/**
 * 信道图下面的信道号，每个标在它的频率位置（居中），两头的不出边。
 * 离前一个标签不到 6 dp 的跳过不画：5 GHz 的「149」「165」挨在一起会读成一个数。
 */
@Composable
private fun ChannelTicks(ticks: List<ChannelTick>, modifier: Modifier) {
    val style = ToolboxTheme.typography.numericLabel
    val color = ToolboxTheme.colors.ink
    Layout(
        content = {
            ticks.forEach { NumericText(it.channel.toString(), style = style, color = color, autoShrink = false) }
        },
        modifier = modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0)) }
        val width = constraints.maxWidth
        val height = placeables.maxOfOrNull { it.height } ?: 0
        val minGap = 6.dp.roundToPx()
        layout(width, height) {
            var lastRight = Int.MIN_VALUE / 2
            placeables.forEachIndexed { i, p ->
                val center = (ticks[i].position * width).toInt()
                val x = (center - p.width / 2).coerceIn(0, (width - p.width).coerceAtLeast(0))
                if (x < lastRight + minGap) return@forEachIndexed
                p.place(x, 0)
                lastRight = x + p.width
            }
        }
    }
}
