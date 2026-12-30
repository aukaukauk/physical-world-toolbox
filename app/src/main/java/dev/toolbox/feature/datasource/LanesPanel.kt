package dev.toolbox.feature.datasource

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLine
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.SeriesPainter
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.drawLane
import dev.toolbox.ui.components.faded
import dev.toolbox.ui.components.liveDrawWithCache
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPacedText
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 一个分量一行（厂商私有的原始数组、方向、事件）：左边是第几个（知道含义的写含义），中间是最近 10 秒的走势、末端一个圆点，
 * 右边是现在的值。各行的纵轴各按自己的大小来，行与行之间不能比高低。
 *
 * @param values 最近一条读数；还没有时传空的，面板空着，来了再展开各行。各行的数字自己去读，读数来了只更新变了的那几个。
 */
@Composable
internal fun LanesPanel(category: Category, values: () -> List<Float>, meanings: List<Int>, minSpan: Float, buffer: TimeSeriesBuffer) {
    val now by rememberStructure(values) { minOf(values().size, SensorLayouts.MAX_LANES) }
    val count = rememberLastNonNull(now.takeIf { it > 0 }) ?: 0
    val motion = ToolboxTheme.motion
    val missing = stringResource(R.string.value_missing)
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val named = meanings.isNotEmpty()
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 116.dp)
            .background(category.color.container, ToolboxTheme.shapes.panel)
            .padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 10.dp),
    ) {
        AnimatedVisibility(visible = now > 0, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            Column {
                for (lane in 0 until count) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = if (count > 6) 52.dp else 62.dp)
                            .semantics(mergeDescendants = true) { },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            meanings.getOrNull(lane)?.let { stringResource(it) } ?: (lane + 1).toString(),
                            Modifier
                                .width(if (named) 84.dp else 28.dp)
                                .padding(end = 6.dp),
                            style = typography.segment,
                            color = colors.ink,
                        )
                        LaneTrace(buffer, lane, minSpan, Modifier.weight(1f).height(44.dp), hole = category.color.container)
                        NumericText(
                            rememberPacedText { values().getOrNull(lane)?.let(DetailFormat::smart) ?: missing },
                            Modifier
                                .width(96.dp)
                                .padding(start = 12.dp),
                            style = typography.readingStat,
                            color = colors.ink,
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LaneTrace(buffer: TimeSeriesBuffer, lane: Int, minSpan: Float, modifier: Modifier, hole: Color) {
    val ink = ToolboxTheme.colors.ink
    val white = ToolboxTheme.colors.card
    val series = remember { SeriesPainter() }
    val line = ChartLine(ink, 2.4.dp)
    val presence = rememberPresence(!buffer.isEmpty)
    Spacer(
        modifier.liveDrawWithCache {
            val dot = 6.dp.toPx()
            val margin = dot + 2.dp.toPx()
            onDrawBehind {
                val shown = presence.value
                val end = drawLane(
                    series, buffer, lane, line.faded(shown), WINDOW_MILLIS, right = size.width - margin, top = margin, bottom = size.height - margin, minSpan = minSpan,
                ) ?: return@onDrawBehind
                val at = Offset(size.width - margin, end)
                drawCircle(hole, margin, at, alpha = shown)
                drawCircle(white, dot, at, alpha = shown)
                drawCircle(ink, dot - 1.dp.toPx(), at, alpha = shown, style = Stroke(2.dp.toPx()))
            }
        },
    )
}

private const val WINDOW_MILLIS = 10_000L
