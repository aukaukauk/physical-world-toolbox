package dev.toolbox.feature.metronome

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.DragHeading
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.rememberFlingAlong
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 速度刻度：一格 1 BPM，左右拖或甩，中间的针指着现在的速度，松手停在整格上。每 10 格写一个数。
 * 位置只在绘制阶段读，拖的时候不重组，只重画刻度这一条。
 */
@Composable
internal fun TempoRuler(bpm: Int, onBpm: (Int) -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val labelStyle = ToolboxTheme.typography.numericAxis
    val motion = ToolboxTheme.motion
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val density = LocalDensity.current
    val gapPx = with(density) { TickGap.toPx() }
    val report by rememberUpdatedState(onBpm)
    val shown by rememberUpdatedState(bpm)
    var position by remember { mutableFloatStateOf(bpm.toFloat()) }
    val heading = remember(density) { DragHeading(density) }
    val drag = rememberScrollableState { delta ->
        heading.move(Offset(delta, 0f))
        val before = position
        // 往右拖，露出左边更慢的速度
        position = (before - delta / gapPx).coerceIn(SLOWEST, FASTEST)
        val next = position.roundToInt()
        if (next != shown) report(next)
        (before - position) * gapPx
    }
    // 松手以后，或者速度从别处改了（直接输入、点按测速）：滑到现在的速度
    LaunchedEffect(bpm, drag.isScrollInProgress) {
        if (!drag.isScrollInProgress && position != bpm.toFloat()) {
            animate(position, bpm.toFloat(), animationSpec = motion.layoutChange()) { value, _ -> position = value }
        }
    }
    val description = stringResource(R.string.metronome_ruler)
    val stateText = stringResource(R.string.metronome_bpm, bpm)
    LiveCanvas(
        modifier
            .fillMaxWidth()
            .height(RulerHeight)
            .scrollable(drag, Orientation.Horizontal, flingBehavior = rememberFlingAlong(heading))
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = stateText
                progressBarRangeInfo = ProgressBarRangeInfo(bpm.toFloat(), SLOWEST..FASTEST)
                setProgress { to ->
                    report(to.coerceIn(SLOWEST, FASTEST).roundToInt())
                    true
                }
            },
        // 两头的数字有一半在外面
        bleed = 24.dp,
    ) {
        val half = size.width / 2 / gapPx
        val first = ceil(maxOf(position - half, SLOWEST)).toInt()
        val last = floor(minOf(position + half, FASTEST)).toInt()
        val bottom = TickBottom.toPx()
        for (n in first..last) {
            val x = center.x + (n - position) * gapPx
            // 越往两边越淡
            val fade = 1f - ((abs(n - position)) / (half + 1f)).let { it * it }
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
        drawLine(colors.inkFill, Offset(center.x, 3.dp.toPx()), Offset(center.x, bottom + 3.dp.toPx()), 5.dp.toPx(), StrokeCap.Round)
    }
}

private const val SLOWEST = MetronomeMath.MIN_BPM.toFloat()
private const val FASTEST = MetronomeMath.MAX_BPM.toFloat()
private val RulerHeight = 72.dp
private val TickGap = 9.dp
private val TickBottom = 40.dp
private val TickShort = 14.dp
private val TickMiddle = 22.dp
private val TickLong = 30.dp
