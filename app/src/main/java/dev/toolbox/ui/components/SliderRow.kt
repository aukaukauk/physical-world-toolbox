package dev.toolbox.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt

/**
 * 一行滑条：名称在左，中间是滑条，右边是现在的值。拖或者点滑条的任意位置都行；值是整数，拖的时候一格一格地报。
 *
 * 用在「大概调到哪就行」的量上（音量、时长）。要准确数字的量用能直接输入的读数。
 *
 * @param value 现在的值，在 [range] 里。
 * @param text 右边写的数字，[unit] 是它的单位；写的是字（「不限」）时单位为空。
 * @param stops 只有几档时在每一档的位置点一个点，看得出一共几档。
 */
@Composable
fun SliderRow(
    label: String,
    value: Int,
    range: IntRange,
    text: String,
    unit: String,
    onValue: (Int) -> Unit,
    modifier: Modifier = Modifier,
    stops: Boolean = false,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val report by rememberUpdatedState(onValue)
    val shown by rememberUpdatedState(value)
    val ring = with(LocalDensity.current) { ThumbRing.toPx() }
    val inset = with(LocalDensity.current) { ThumbRadius.toPx() }
    val stroke = remember(ring) { Stroke(ring) }
    val track = colors.ink.copy(alpha = 0.10f)
    val stopColor = colors.ink.copy(alpha = 0.35f)
    var width by remember { mutableIntStateOf(0) }
    var finger by remember { mutableFloatStateOf(0f) }

    // 手指在哪就是哪一格；同一格里移动不重复报
    fun reportAt(x: Float) {
        val usable = width - 2 * inset
        if (usable <= 0f) return
        val f = ((x - inset) / usable).coerceIn(0f, 1f)
        val next = range.first + (f * (range.last - range.first)).roundToInt()
        if (next != shown) report(next)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(RowHeight)
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = "$text $unit".trim()
                progressBarRangeInfo = ProgressBarRangeInfo(
                    value.toFloat(),
                    range.first.toFloat()..range.last.toFloat(),
                    steps = (range.last - range.first - 1).coerceAtLeast(0),
                )
                setProgress { target ->
                    report(target.roundToInt().coerceIn(range))
                    true
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = typography.bodyStrong, color = colors.ink, maxLines = 1, softWrap = false)
        Canvas(
            Modifier
                .padding(horizontal = 16.dp)
                .weight(1f)
                .height(RowHeight)
                .pointerInput(range) { detectTapGestures { reportAt(it.x) } }
                .draggable(
                    state = rememberDraggableState { delta ->
                        finger += delta
                        reportAt(finger)
                    },
                    orientation = Orientation.Horizontal,
                    onDragStarted = {
                        finger = it.x
                        reportAt(it.x)
                    },
                ),
        ) {
            width = size.width.roundToInt()
            val f = (value - range.first).toFloat() / (range.last - range.first)
            val x = inset + f * (size.width - 2 * inset)
            val h = TrackHeight.toPx()
            val top = center.y - h / 2
            val corner = CornerRadius(h / 2)
            drawRoundRect(track, Offset(0f, top), Size(size.width, h), corner)
            drawRoundRect(colors.inkFill, Offset(0f, top), Size(x, h), corner)
            if (stops) {
                val count = range.last - range.first
                for (i in 0..count) {
                    val at = inset + (size.width - 2 * inset) * i / count
                    drawCircle(if (at < x) colors.card else stopColor, StopRadius.toPx(), Offset(at, center.y))
                }
            }
            drawCircle(colors.card, inset, Offset(x, center.y))
            drawCircle(colors.inkFill, inset - ring / 2, Offset(x, center.y), style = stroke)
        }
        // 位置按最长的数字留好，数字变长变短时滑条不跟着伸缩
        Box(Modifier.widthIn(min = ValueWidth), contentAlignment = Alignment.CenterEnd) {
            if (unit.isEmpty() && text.none(Char::isDigit)) {
                Text(text, style = typography.bodyStrong, color = colors.ink, maxLines = 1, softWrap = false)
            } else {
                HeroReading(text, unit.ifEmpty { null }, style = typography.readingRow, unitStyle = typography.bodyStrong, keepHeight = false)
            }
        }
    }
}

private val RowHeight = 48.dp
private val TrackHeight = 8.dp
private val ThumbRadius = 12.dp
private val ThumbRing = 4.dp
private val StopRadius = 1.5.dp
private val ValueWidth = 74.dp

@Preview(name = "滑条", widthDp = 360)
@Composable
private fun SliderRowPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp)) {
            ControlCard {
                SliderRow("时长", 10, 1..60, "10", "秒", {})
                SliderRow("音量", -36, -36..0, "−36", "dB", {})
                SliderRow("音量", 0, -36..0, "0", "dB", {})
                SliderRow("录制时长", 3, 0..3, "不限", "", {}, stops = true)
            }
        }
    }
}
