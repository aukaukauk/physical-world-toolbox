package dev.toolbox.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** 这一帧刻度停在第几格（带小数），一格多少像素。只在绘制时用。 */
class RulerFrame(val position: Float, val gap: Float, private val range: ClosedFloatingPointRange<Float>) {
    /** 从中间到画布边上有几格。 */
    fun half(scope: DrawScope): Float = scope.size.width / 2 / gap

    /** 看得见的每一格：第几格，画在哪，离中间几格。[spare] 是两边多画几格。 */
    inline fun DrawScope.ticks(spare: Float = 0f, draw: (n: Int, x: Float, away: Float) -> Unit) {
        val half = half(this) + spare
        for (n in first(half)..last(half)) draw(n, center.x + (n - position) * gap, abs(n - position))
    }

    fun first(half: Float): Int = ceil(maxOf(position - half, range.start) - EDGE).toInt()

    // 头上正好是一格时，别因为浮点误差少画一条
    fun last(half: Float): Int = floor(minOf(position + half, range.endInclusive) + EDGE).toInt()

    private companion object {
        const val EDGE = 0.01f
    }
}

/**
 * 左右拖或甩的刻度：中间一根针不动，刻度从下面滑过，松手停在报出去的值上。节拍器的速度、声音发生器的音名、频闪灯的频率都用它，
 * 刻度线和字各自在 [draw] 里画。位置只在绘制阶段读，拖的时候不重组，只重画这一条。
 *
 * @param value 现在的值在第几格，可以带小数（停在两格之间）。从别处改了（直接输入）时滑过去。
 * @param range 第一格和最后一格，拖到头就是到头了。
 * @param gap 一格多宽。
 * @param onDrag 手指拖到第几格，由调用方换算、取整再改 [value]。
 * @param description 读屏念的名称，[stateText] 是现在的值。
 */
@Composable
fun DragRuler(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    gap: Dp,
    onDrag: (Float) -> Unit,
    description: String,
    stateText: String,
    modifier: Modifier = Modifier,
    draw: DrawScope.(RulerFrame) -> Unit,
) {
    val motion = ToolboxTheme.motion
    val density = LocalDensity.current
    val gapPx = with(density) { gap.toPx() }
    val report by rememberUpdatedState(onDrag)
    val limits by rememberUpdatedState(range)
    var position by remember { mutableFloatStateOf(value) }
    val heading = remember(density) { DragHeading(density) }
    val drag = rememberScrollableState { delta ->
        heading.move(Offset(delta, 0f))
        val before = position
        // 往右拖，露出左边更小的值
        position = (before - delta / gapPx).coerceIn(limits)
        report(position)
        (before - position) * gapPx
    }
    // 松手以后，或者值从别处改了：滑到现在的值
    LaunchedEffect(value, drag.isScrollInProgress) {
        if (!drag.isScrollInProgress && position != value) {
            animate(position, value, animationSpec = motion.layoutChange()) { at, _ -> position = at }
        }
    }
    LiveCanvas(
        modifier
            .scrollable(drag, Orientation.Horizontal, flingBehavior = rememberFlingAlong(heading))
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = stateText
                progressBarRangeInfo = ProgressBarRangeInfo(value, range)
                setProgress { to ->
                    report(to.coerceIn(limits))
                    true
                }
            },
        // 两头的字有一半在外面，大字号下还可能比画布低一点
        bleed = 24.dp,
    ) {
        draw(RulerFrame(position, gapPx, limits))
    }
}
