package dev.toolbox.feature.pitch

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 最近 10 秒的音高曲线：纵轴按音高等距，右边标频率；最新的点在最右边，有声音时末端画一个圆点；有中位数时画一条虚线。
 *
 * 纵轴平时是说话的范围，这时左边画两根竖条，是两段参考范围（深的在低处，白的在高处，中间重叠）；声音不在里面时
 * 纵轴平滑地移过去，竖条淡出，刻度换一组。圆点、虚线、清空时的曲线都淡入淡出，淡出时画最后的样子。
 */
@Composable
internal fun PitchCurvePlot(curve: PitchCurve, window: CurveWindow, medianHz: Double?, live: Boolean, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val axisColor = Category.SOUND.color.onContainerSecondary
    val axisStyle = ToolboxTheme.typography.numericAxis
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val line = remember(density) { with(density) { Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) } }
    val dash = remember(density) { with(density) { PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())) } }
    val path = remember { Path() }

    val low by animateFloatAsState(window.low.toFloat(), motion.layoutChange(), label = "pitch-axis-low")
    val high by animateFloatAsState(window.high.toFloat(), motion.layoutChange(), label = "pitch-axis-high")
    val bands by animateFloatAsState(if (window == CurveWindow.SPEECH) 1f else 0f, motion.stateChange(), label = "pitch-bands")
    val marks = rememberValueSwap(window, remember(window) { CurveMath.marks(window) }, waiting = false)

    val traced = curve.values.any { !it.isNaN() }
    val shownCurve = rememberLastNonNull(curve.takeIf { traced }) ?: curve
    val curvePresence = rememberPresence(traced)
    val shownMedian = rememberLastNonNull(medianHz)
    val medianPresence = rememberPresence(medianHz != null)
    val end = if (live) curve.values.last().takeUnless { it.isNaN() } else null
    val shownEnd = rememberLastNonNull(end)
    val dotPresence = rememberPresence(end != null)

    Canvas(modifier) {
        fun y(hz: Double) = size.height * (1f - CurveMath.fraction(hz, low, high))
        val left = StripGutter.toPx() * bands
        val right = size.width - AxisGutter.toPx()
        clipRect {
            if (bands > 0f) {
                val w = 8.dp.toPx()
                val lowTop = y(CurveMath.LOW_BAND_TO_HZ)
                drawRoundRect(
                    color = colors.ink,
                    topLeft = Offset(0f, lowTop),
                    size = Size(w, y(CurveMath.LOW_BAND_FROM_HZ) - lowTop),
                    cornerRadius = CornerRadius(w / 2),
                    alpha = 0.45f * bands,
                )
                val highTop = y(CurveMath.HIGH_BAND_TO_HZ)
                drawRoundRect(
                    color = colors.card,
                    topLeft = Offset(w + 3.dp.toPx(), highTop),
                    size = Size(w, y(CurveMath.HIGH_BAND_FROM_HZ) - highTop),
                    cornerRadius = CornerRadius(w / 2),
                    alpha = bands,
                )
            }
            for (hz in marks.shown) {
                val at = y(hz.toDouble())
                drawLine(colors.ink, Offset(left, at), Offset(right, at), 1.dp.toPx(), alpha = 0.12f * marks.alpha())
                val label = measurer.measure(hz.toString(), axisStyle, softWrap = false, maxLines = 1)
                drawText(label, axisColor, Offset(size.width - label.size.width, at - label.size.height / 2f), alpha = marks.alpha())
            }
        }
        clipRect(left = left, right = right) {
            if (shownMedian != null) {
                val at = y(shownMedian)
                drawLine(
                    color = colors.ink,
                    start = Offset(left, at),
                    end = Offset(right, at),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = dash,
                    alpha = 0.6f * medianPresence.value,
                )
            }
            // 末端留出圆点的半径，圆点不被裁掉；NaN 处断开，单独一个点画成小圆点
            val values = shownCurve.values
            val dot = DotRadius.toPx()
            val step = (right - left - dot) / (values.size - 1)
            val alpha = curvePresence.value
            path.reset()
            var penDown = false
            for (i in values.indices) {
                val v = values[i]
                if (v.isNaN()) {
                    penDown = false
                    continue
                }
                val x = left + i * step
                val at = y(v.toDouble())
                when {
                    penDown -> path.lineTo(x, at)
                    i + 1 >= values.size || values[i + 1].isNaN() -> drawCircle(colors.ink, line.width / 2, Offset(x, at), alpha)
                    else -> path.moveTo(x, at)
                }
                penDown = true
            }
            drawPath(path, colors.ink, alpha = alpha, style = line)
            if (shownEnd != null) drawCircle(colors.ink, dot, Offset(right - dot, y(shownEnd.toDouble())), alpha = dotPresence.value)
        }
    }
}

private val AxisGutter = 36.dp
private val StripGutter = 26.dp

/** 有声音时曲线末端的圆点。 */
private val DotRadius = 6.dp
