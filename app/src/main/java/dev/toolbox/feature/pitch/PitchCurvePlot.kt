package dev.toolbox.feature.pitch

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.LineMesh
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.StillPicture
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlinx.coroutines.flow.StateFlow

/**
 * 最近 10 秒的音高曲线：纵轴按音高等距，右边标频率；最新的点在最右边，有声音时末端画一个圆点；有中位数时画一条虚线。
 *
 * 纵轴平时是说话的范围，这时左边画两根竖条，是两段参考范围（深的在低处，白的在高处，中间重叠）；声音不在里面时
 * 纵轴平滑地移过去，竖条淡出，刻度换一组。圆点、虚线、清空时的曲线都淡入淡出，淡出时画最后的样子。
 *
 * 曲线每 20 ms 就是新的一份，只在这里收、画的时候才读，来一份只重画这一块。
 */
@Composable
internal fun PitchCurvePlot(state: State<PitchUiState>, curve: StateFlow<PitchCurve>, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val axisColor = Category.SOUND.color.onContainerSecondary
    val axisStyle = ToolboxTheme.typography.numericAxis
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val dash = remember(density) { with(density) { PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())) } }
    val line = remember { LineMesh() }
    // 竖条和刻度只在换纵轴的那一会儿动，平时贴上次画好的
    val axis = remember(colors, axisColor, axisStyle, density) { StillPicture() }
    val last = remember { LastDrawn() }

    val latest = curve.collectAsStateWhenSettled()
    val window by rememberStructure(state) { state.value.window }
    val traced by rememberStructure(state) { state.value.traced }
    val measured by rememberStructure(state) { state.value.stats != null }
    // 此刻有没有声音：末端的圆点跟着它
    val sounding = rememberStructure(state, latest) {
        !state.value.paused && state.value.reading != null && !latest.value.values.last().isNaN()
    }

    val low by animateFloatAsState(window.low.toFloat(), motion.layoutChange(), label = "pitch-axis-low")
    val high by animateFloatAsState(window.high.toFloat(), motion.layoutChange(), label = "pitch-axis-high")
    val bands by animateFloatAsState(if (window == CurveWindow.SPEECH) 1f else 0f, motion.stateChange(), label = "pitch-bands")
    val marks = rememberValueSwap(window, remember(window) { CurveMath.marks(window) }, waiting = false)
    val curvePresence = rememberPresence(traced)
    val medianPresence = rememberPresence(measured)
    val dotPresence = rememberPresence(sounding.value)

    LiveCanvas(modifier) {
        val now = latest.value
        if (now.traced) last.curve = now
        state.value.stats?.let { last.medianHz = it.medianHz }
        val end = now.values.last()
        if (sounding.value && !end.isNaN()) last.endHz = end

        // 曲线上几百个点都要换算，纵轴的上下限一帧只取一次
        val bottomStep = low
        val topStep = high
        fun y(hz: Double) = size.height * (1f - CurveMath.fraction(hz, bottomStep, topStep))
        val left = StripGutter.toPx() * bands
        val right = size.width - AxisGutter.toPx()
        axis.draw(this, AxisKey(bottomStep, topStep, bands, marks.shown, marks.alpha())) {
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
        }
        clipRect(left = left, right = right) {
            if (!last.medianHz.isNaN()) {
                val at = y(last.medianHz)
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
            val values = last.curve.values
            val dot = DotRadius.toPx()
            val step = (right - left - dot) / (values.size - 1)
            line.draw(this, colors.ink.copy(alpha = colors.ink.alpha * curvePresence.value), 3.dp.toPx(), left, right) {
                var penDown = false
                for (i in values.indices) {
                    val v = values[i]
                    if (v.isNaN()) {
                        penDown = false
                        continue
                    }
                    val x = left + i * step
                    val at = y(v.toDouble())
                    if (penDown) lineTo(x, at) else moveTo(x, at)
                    penDown = true
                }
            }
            if (!last.endHz.isNaN()) drawCircle(colors.ink, dot, Offset(right - dot, y(last.endHz.toDouble())), alpha = dotPresence.value)
        }
    }
}

/** 淡出时接着画的那一份：最后一条有点的曲线，最后的中位数和末端（还没有过是 NaN）。只在绘制时读写，不是状态。 */
private class LastDrawn {
    var curve = PitchCurve.EMPTY
    var medianHz = Double.NaN
    var endHz = Float.NaN
}

/** 纵轴、竖条、刻度画成什么样由这几样决定。 */
private data class AxisKey(val low: Float, val high: Float, val bands: Float, val marks: List<Int>, val alpha: Float)

private val AxisGutter = 36.dp
private val StripGutter = 26.dp

/** 有声音时曲线末端的圆点。 */
private val DotRadius = 6.dp
