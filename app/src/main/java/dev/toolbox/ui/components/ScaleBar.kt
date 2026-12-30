package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt

/** 刻度条下面的一个刻度文字：[at] 是 0..1 的位置。 */
@Immutable
data class ScaleMark(val at: Float, val text: String)

/**
 * 主读数区里的刻度条：一条细底轨，一个深色圆点停在读数的位置，下面一排刻度文字。照度计、色温计、音高共用。
 *
 * [position] 是 0..1 的当前位置，**在绘制阶段读**，读数每秒几十次也只重绘这一条。圆点不另加过渡
 * （读数已经按帧合并，再补过渡只会落后）；没有读数时停在最后的位置淡出，来了读数在当时的位置淡入。
 *
 * @param labelColor 刻度文字的颜色，用所在分类的次要文字色。
 * @param live 有没有读数；为 null 时看 [position] 是不是 null。
 * @param centerMark 正中画一条竖线（音准的位置）。
 * @param description 读屏念的一句；为 null 时读屏跳过（读数在上面已经念了）。
 * @param full 全屏里用：整条放大，不跟系统字号。
 */
@Composable
fun ScaleBar(
    position: () -> Float?,
    marks: List<ScaleMark>,
    labelColor: Color,
    modifier: Modifier = Modifier,
    live: Boolean? = null,
    centerMark: Boolean = false,
    description: String? = null,
    full: Boolean = false,
) {
    if (full) {
        val density = LocalDensity.current.density
        CompositionLocalProvider(LocalDensity provides Density(density * FULL_SCALE, fontScale = 1f)) {
            ScaleBar(position, marks, labelColor, modifier, live, centerMark, description)
        }
        return
    }
    val colors = ToolboxTheme.colors
    val known by rememberStructure(position) { position()?.isFinite() == true }
    val presence = rememberPresence(live ?: known)
    // 最后画过的位置（NaN 表示还没有读数）；只在绘制阶段读写，不是状态
    val last = remember { floatArrayOf(Float.NaN) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clearAndSetSemantics { if (description != null) contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LiveCanvas(Modifier.fillMaxWidth().height(DotSize)) {
            val track = TrackHeight.toPx()
            val radius = size.height / 2f
            drawRoundRect(
                color = colors.scaleTrack,
                topLeft = Offset(0f, (size.height - track) / 2f),
                size = Size(size.width, track),
                cornerRadius = CornerRadius(track / 2f),
            )
            if (centerMark) {
                val width = 4.dp.toPx()
                drawRoundRect(colors.ink, Offset((size.width - width) / 2f, 0f), Size(width, size.height), CornerRadius(width / 2f))
            }
            position()?.takeIf { it.isFinite() }?.let { last[0] = it }
            val at = last[0]
            val alpha = presence.value
            if (alpha > 0f && !at.isNaN()) {
                // 两端各留半个圆点，贴边时也是完整的
                val x = radius + at.coerceIn(0f, 1f) * (size.width - 2f * radius)
                drawCircle(colors.ink, radius, Offset(x, radius), alpha = alpha)
            }
        }
        ScaleMarks(marks, labelColor)
    }
}

/** 刻度文字：两头的贴边，中间的居中对着自己的位置（和圆点走的是同一段）。 */
@Composable
private fun ScaleMarks(marks: List<ScaleMark>, color: Color) {
    val style = ToolboxTheme.typography.numericAxis
    Layout(content = { marks.forEach { Text(it.text, style = style, color = color, softWrap = false, maxLines = 1) } }) { measurables, constraints ->
        val width = constraints.maxWidth
        val radius = DotSize.toPx() / 2f
        val placeables = measurables.map { it.measure(Constraints()) }
        layout(width, placeables.maxOfOrNull { it.height } ?: 0) {
            placeables.forEachIndexed { i, p ->
                val at = marks[i].at
                val x = when {
                    at <= 0f -> 0
                    at >= 1f -> width - p.width
                    else -> (radius + at * (width - 2f * radius) - p.width / 2f).roundToInt()
                }
                p.placeRelative(x, 0)
            }
        }
    }
}

private val DotSize = 28.dp
private val TrackHeight = 8.dp
private const val FULL_SCALE = 1.5f

@Preview(name = "刻度条", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ScaleBarPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val light = ToolboxTheme.categories.light
            InstrumentPanel(light.container) {
                ScaleBar({ 0.38f }, listOf(ScaleMark(0f, "2000"), ScaleMark(0.44f, "5500"), ScaleMark(1f, "10000")), light.onContainerSecondary)
            }
            val sound = ToolboxTheme.categories.sound
            InstrumentPanel(sound.container) {
                ScaleBar({ 1f }, listOf(ScaleMark(0f, "−50"), ScaleMark(1f, "+50")), sound.onContainerSecondary, centerMark = true)
            }
        }
    }
}
