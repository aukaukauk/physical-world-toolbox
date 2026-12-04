package dev.toolbox.feature.wifisignal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 信道占用图：每个接入点画成一块顶部圆角的框，横向是它占用的那段频率，高度按信号强弱。
 * 当前连接实心，其余只画边框（重叠的地方看得出几个接入点挤在一起）。底下一条基线。
 */
@Composable
internal fun ChannelChart(blocks: List<ChannelBlock>, description: String, emptyText: String?, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(CHART_HEIGHT)
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val baseline = 2.dp.toPx()
            val bottom = size.height - baseline
            drawRect(colors.track, Offset(0f, bottom), Size(size.width, baseline))
            val stroke = 3.dp.toPx()
            val radius = 10.dp.toPx()
            val path = Path()
            for (b in blocks) {
                val left = b.from * size.width
                val right = b.to * size.width
                val w = right - left
                if (w < 1f) continue
                val top = bottom - b.height * bottom
                val r = minOf(radius, w / 2f, (bottom - top) / 2f)
                if (b.current) {
                    path.reset()
                    path.addRoundRect(
                        RoundRect(
                            left = left, top = top, right = right, bottom = bottom,
                            topLeftCornerRadius = CornerRadius(r), topRightCornerRadius = CornerRadius(r),
                        ),
                    )
                    drawPath(path, colors.ink)
                } else {
                    // 边框画在块的里面，不压到相邻的块上；底边不画，和基线连在一起
                    val half = stroke / 2f
                    val l = left + half
                    val rt = right - half
                    val t = top + half
                    val rr = minOf(r, (rt - l) / 2f).coerceAtLeast(0f)
                    path.reset()
                    path.moveTo(l, bottom)
                    path.lineTo(l, t + rr)
                    path.quadraticTo(l, t, l + rr, t)
                    path.lineTo(rt - rr, t)
                    path.quadraticTo(rt, t, rt, t + rr)
                    path.lineTo(rt, bottom)
                    drawPath(path, colors.ink, style = Stroke(width = stroke, join = StrokeJoin.Round))
                }
            }
        }
        if (blocks.isEmpty() && emptyText != null) {
            Text(emptyText, style = ToolboxTheme.typography.label, color = colors.inkSecondary)
        }
    }
}

/** 信道图下面的信道号，每个标在它的频率位置（居中），两头的不出边。 */
@Composable
internal fun ChannelTicks(ticks: List<ChannelTick>, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val style = ToolboxTheme.typography.numericAxis.copy(fontWeight = FontWeight.Bold)
    Layout(
        content = {
            ticks.forEach { NumericText(it.channel.toString(), style = style, color = colors.inkSecondary, autoShrink = false) }
        },
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics { },
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0)) }
        val width = constraints.maxWidth
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(width, height) {
            placeables.forEachIndexed { i, p ->
                val center = (ticks[i].position * width).toInt()
                val x = (center - p.width / 2).coerceIn(0, (width - p.width).coerceAtLeast(0))
                p.place(x, 0)
            }
        }
    }
}

private val CHART_HEIGHT = 110.dp
