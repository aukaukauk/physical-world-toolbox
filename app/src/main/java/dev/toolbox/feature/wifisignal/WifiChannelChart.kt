package dev.toolbox.feature.wifisignal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.ceil

/**
 * 主读数区下半截的信道图：每个热点一座小山，横向是它占用的那段频率，高度按信号强弱；涂实的是当前连接，山顶上写着信道号。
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
        ChannelHills(shown.blocks, shown.channel, inset, swap.alpha)
        ChannelTicks(shown.ticks, inset.then(fade).padding(top = 8.dp, bottom = 14.dp))
    }
}

private data class Shown(val blocks: List<ChannelBlock>, val ticks: List<ChannelTick>, val channel: String?)

/**
 * 同一信道上的几座小山两侧是重合的，分开描边会在边缘叠出锯齿，所以全部轮廓合成一条路径只描一次。
 * 小山先画进位图，数据或大小变了才重画。
 *
 * @param alpha 小山和信道号的透明度，绘制时读；底下的基线一直在。
 */
@Composable
private fun ChannelHills(blocks: List<ChannelBlock>, channel: String?, modifier: Modifier, alpha: () -> Float) {
    val colors = ToolboxTheme.colors
    val measurer = rememberTextMeasurer()
    val style = ToolboxTheme.typography.readingInline
    val label = remember(channel, style, measurer) { channel?.let { measurer.measure(it, style) } }
    val chart = Modifier.drawWithCache {
        val line = 3.dp.toPx()
        val outline = OUTLINE.toPx()
        val bottom = size.height - line / 2
        val current = blocks.lastOrNull { it.current }
        // 图里有当前连接时，最高的一座上面还要写得下信道号
        val room = bottom - if (current != null && label != null) LABEL_ROOM.toPx() else outline / 2
        // 贴着图边的描边有一半在外面，位图左右各宽出一条
        val hills = if (blocks.isEmpty()) null else hillsBitmap(blocks, bottom, room, outline, colors.ink, colors.card)
        onDrawBehind {
            val a = alpha()
            if (hills != null) drawImage(hills, Offset(-ceil(outline), 0f), a)
            if (current != null && label != null) {
                val center = (current.from + current.to) / 2 * size.width
                val x = (center - label.size.width / 2f).coerceIn(0f, size.width - label.size.width)
                drawText(label, colors.ink, Offset(x, bottom - current.height * room - 2.dp.toPx() - label.size.height), a)
            }
            drawLine(colors.ink, Offset(line / 2, bottom), Offset(size.width - line / 2, bottom), line, StrokeCap.Round)
        }
    }
    Spacer(modifier.fillMaxWidth().height(162.dp).then(chart))
}

/** 所有小山画成一张位图，左右各比图宽出 [outline]（取整到像素）。 */
private fun CacheDrawScope.hillsBitmap(
    blocks: List<ChannelBlock>,
    bottom: Float,
    room: Float,
    outline: Float,
    ink: Color,
    card: Color,
): ImageBitmap {
    val margin = ceil(outline)
    val bitmap = ImageBitmap(ceil(size.width + 2 * margin).toInt(), ceil(size.height).toInt().coerceAtLeast(1))
    val hill = Path()
    val outlines = Path()
    CanvasDrawScope().draw(this, layoutDirection, Canvas(bitmap), Size(bitmap.width.toFloat(), bitmap.height.toFloat())) {
        for (b in blocks) {
            val left = margin + b.from * (size.width - 2 * margin)
            val right = margin + b.to * (size.width - 2 * margin)
            if (right - left < 1f) continue
            hill.hill(left, right, bottom, b.height * room)
            if (b.current) drawPath(hill, ink) else drawPath(hill, card, alpha = NEIGHBOR_ALPHA)
            outlines.addPath(hill)
        }
        drawPath(outlines, ink, style = Stroke(outline, join = StrokeJoin.Round))
    }
    return bitmap
}

/** 一座左右对称的小山：两侧接近竖直地升起，山顶是宽的圆弧。 */
private fun Path.hill(left: Float, right: Float, bottom: Float, height: Float) {
    val mid = (left + right) / 2
    val half = (right - left) / 2
    val top = bottom - height
    val shoulder = bottom - height * 0.7f
    rewind()
    moveTo(left, bottom)
    cubicTo(left, shoulder, mid - half * HILL_ROUNDNESS, top, mid, top)
    cubicTo(mid + half * HILL_ROUNDNESS, top, right, shoulder, right, bottom)
    close()
}

/** 山顶有多宽：0 是尖的，1 接近平顶。 */
private const val HILL_ROUNDNESS = 0.72f

private val LABEL_ROOM = 22.dp

private val OUTLINE = 2.5.dp

/** 别的热点填半透明的白，叠在一起的地方更白；每一座都有描边，数得出有几个。 */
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
