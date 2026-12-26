package dev.toolbox.ui.components

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxColors
import kotlin.math.cos
import kotlin.math.sin

/*
 * 主读数区里几页共用的图形：一圈刻度、标出「现在在这里」的圆点、空间站和卫星。角度从正右方起、顺时针，和 Canvas 一致。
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
    drawLine(
        color = colors.ink,
        start = pointOnDial(center, outer - length, degrees),
        end = pointOnDial(center, outer, degrees),
        strokeWidth = (TICK_WIDTH + (LIT_TICK_WIDTH - TICK_WIDTH) * lit) * unit,
        cap = StrokeCap.Round,
        alpha = TICK_ALPHA + (1f - TICK_ALPHA) * lit,
    )
}

/** 空间站、卫星：深色的舱体，左右各两块白色太阳翼。[tilt] 是顺时针转过的角度，[scale] 为 1 时翼展约 49 dp。 */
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
