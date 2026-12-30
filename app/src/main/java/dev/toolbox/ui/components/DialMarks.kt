package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxColors
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.cos
import kotlin.math.sin

/*
 * 主读数区里几页共用的图形：一圈刻度、标出「现在在这里」的圆点、卫星。角度从正右方起、顺时针，和 Canvas 一致。
 */

/** 「现在在这里」：深色圆套白点，和 GPS 地球上、海拔山坡上的标记一样。 */
fun DrawScope.drawPositionMark(colors: ToolboxColors, at: Offset, scale: Float = 1f, alpha: Float = 1f) {
    drawCircle(colors.ink, 11.dp.toPx() * scale, at, alpha)
    drawCircle(colors.card, 6.dp.toPx() * scale, at, alpha)
}

/** 圆心 [center]、半径 [radius] 的圆上，[degrees] 方向的那一点。 */
fun pointOnDial(center: Offset, radius: Float, degrees: Float): Offset {
    val a = Math.toRadians(degrees.toDouble())
    return Offset(center.x + radius * cos(a).toFloat(), center.y + radius * sin(a).toFloat())
}

/**
 * 一道刻度，外端在 [outer]、长 [length]。
 *
 * @param lit 读数经过它的程度：0 是淡的细刻度，1 是深的粗刻度。
 * @param unit 设计图上一个单位（表盘直径 350）有多少像素。
 */
fun DrawScope.drawDialTick(colors: ToolboxColors, center: Offset, outer: Float, length: Float, degrees: Float, lit: Float, unit: Float) {
    drawCapsule(
        color = colors.ink.copy(alpha = colors.ink.alpha * (TICK_ALPHA + (1f - TICK_ALPHA) * lit)),
        start = pointOnDial(center, outer - length, degrees),
        end = pointOnDial(center, outer, degrees),
        width = (TICK_WIDTH + (LIT_TICK_WIDTH - TICK_WIDTH) * lit) * unit,
    )
}

/**
 * 拉直了的表盘：横着的一排刻度，走过的变深，圆点停在现在的位置；下面一行数字对着各自的刻度，两头的往里收。
 *
 * @param ticks 分成多少小格。
 * @param at 现在在第几格（0 到 [ticks]，可以不是整数），在绘制阶段读。
 * @param shown 圆点和深色刻度多浓，在绘制阶段读。
 * @param labels 从头到尾平均分的数字，对着的刻度画长。
 */
@Composable
fun TickStrip(ticks: Int, at: () -> Float, shown: () -> Float, labels: List<String>, labelColor: Color, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val measurer = rememberTextMeasurer()
    val style = ToolboxTheme.typography.numericAxis.copy(fontWeight = FontWeight.Bold)
    Spacer(
        modifier
            .fillMaxWidth()
            .height(STRIP_HEIGHT + STRIP_LABELS)
            .liveDrawWithCache {
                val texts = labels.map { measurer.measure(it, style, softWrap = false, maxLines = 1) }
                val inset = 11.dp.toPx() * STRIP_MARK_SCALE
                val tall = STRIP_HEIGHT.toPx()
                val every = (ticks / (labels.size - 1).coerceAtLeast(1)).coerceAtLeast(1)
                fun x(i: Float) = inset + (size.width - 2 * inset) * i / ticks
                onDrawBehind {
                    val now = at()
                    val strong = shown()
                    for (i in 0..ticks) {
                        val lit = (now - i + 1).coerceIn(0f, 1f) * strong
                        val length = if (i % every == 0) tall else tall * 0.6f
                        val width = (TICK_WIDTH + (LIT_TICK_WIDTH - TICK_WIDTH) * lit).dp.toPx()
                        drawCapsule(
                            color = colors.ink.copy(alpha = colors.ink.alpha * (TICK_ALPHA + (1f - TICK_ALPHA) * lit)),
                            start = Offset(x(i.toFloat()), tall - length + width / 2),
                            end = Offset(x(i.toFloat()), tall - width / 2),
                            width = width,
                        )
                    }
                    texts.forEachIndexed { i, text ->
                        val left = (x(i * every.toFloat()) - text.size.width / 2f).coerceIn(0f, size.width - text.size.width)
                        drawText(text, labelColor, Offset(left, size.height - text.size.height))
                    }
                    if (strong > 0f) drawPositionMark(colors, Offset(x(now), tall / 2), STRIP_MARK_SCALE, strong)
                }
            },
    )
}

private val STRIP_HEIGHT = 34.dp

/** 刻度下面的数字，连同中间空的一截。 */
private val STRIP_LABELS = 26.dp
private const val STRIP_MARK_SCALE = 1.15f

/** 卫星：深色的舱体，左右各两块白色太阳翼。[tilt] 是顺时针转过的角度，[scale] 为 1 时翼展约 49 dp。 */
fun DrawScope.drawSpacecraft(colors: ToolboxColors, at: Offset, tilt: Float = 0f, scale: Float = 1f, alpha: Float = 1f) = rotate(tilt, at) {
    val u = 1.dp.toPx() * scale
    val wing = Size(7 * u, 26 * u)
    val corner = CornerRadius(1.5f * u)
    for (x in WINGS) {
        val topLeft = Offset(at.x + (x - 3.5f) * u, at.y - 13 * u)
        drawRoundRect(colors.card, topLeft, wing, corner, alpha = alpha)
        drawRoundRect(colors.ink, topLeft, wing, corner, style = Stroke(2.5f * u), alpha = alpha)
    }
    drawLine(colors.ink, Offset(at.x - 24 * u, at.y), Offset(at.x + 24 * u, at.y), 4 * u, StrokeCap.Round, alpha = alpha)
    drawRoundRect(colors.ink, Offset(at.x - 6 * u, at.y - 9 * u), Size(12 * u, 18 * u), CornerRadius(4 * u), alpha = alpha)
}

/** 四块太阳翼的中心离舱体中心多远。 */
private val WINGS = floatArrayOf(-21f, -12f, 12f, 21f)

private const val TICK_WIDTH = 3f
private const val LIT_TICK_WIDTH = 4.5f
private const val TICK_ALPHA = 0.28f
