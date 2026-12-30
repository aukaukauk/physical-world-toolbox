package dev.toolbox.feature.metronome

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.DragRuler
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt

/** 速度刻度：一格 1 BPM，松手停在整格上，每 10 格写一个数。拖动和回弹见 [DragRuler]。 */
@Composable
internal fun TempoRuler(bpm: Int, onBpm: (Int) -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val labelStyle = ToolboxTheme.typography.numericAxis
    val measurer = rememberTextMeasurer(cacheSize = 32)
    DragRuler(
        value = bpm.toFloat(),
        range = SLOWEST..FASTEST,
        gap = TickGap,
        onDrag = { at -> at.roundToInt().let { if (it != bpm) onBpm(it) } },
        description = stringResource(R.string.metronome_ruler),
        stateText = stringResource(R.string.metronome_bpm, bpm),
        modifier = modifier.fillMaxWidth().height(RulerHeight),
    ) { ruler ->
        val half = ruler.half(this)
        val bottom = TickBottom.toPx()
        with(ruler) {
            ticks { n, x, away ->
                // 越往两边越淡
                val fade = 1f - (away / (half + 1f)).let { it * it }
                val length = when {
                    n % 10 == 0 -> TickLong
                    n % 5 == 0 -> TickMiddle
                    else -> TickShort
                }
                drawLine(
                    color = colors.ink.copy(alpha = fade * if (n % 10 == 0) 0.75f else 0.3f),
                    start = Offset(x, bottom - length.toPx()),
                    end = Offset(x, bottom),
                    strokeWidth = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                if (n % 10 == 0) {
                    val label = measurer.measure(n.toString(), labelStyle, softWrap = false, maxLines = 1)
                    drawText(label, colors.inkSecondary, Offset(x - label.size.width / 2f, bottom + 12.dp.toPx()), alpha = fade)
                }
            }
        }
        drawLine(colors.inkFill, Offset(center.x, 3.dp.toPx()), Offset(center.x, bottom + 3.dp.toPx()), 5.dp.toPx(), StrokeCap.Round)
    }
}

private const val SLOWEST = MetronomeMath.MIN_BPM.toFloat()
private const val FASTEST = MetronomeMath.MAX_BPM.toFloat()
private val RulerHeight = 66.dp
private val TickGap = 9.dp
private val TickBottom = 40.dp
private val TickShort = 14.dp
private val TickMiddle = 22.dp
private val TickLong = 30.dp
