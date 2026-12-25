package dev.toolbox.feature.altitude

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.abs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

/**
 * 一座从海里升起的雪顶山，圆点标出 [altitudeMeters] 在海平面和珠峰之间的什么高度（[PeakGeometry]），海拔为负时在水下。
 * 山画满整个区域，左右和底边贴边；白线是海平面，下面的山颜色变淡。
 * 还没有海拔时只有山；有了以后圆点长出来。平时圆点直接跟着读数，校准让海拔一下差很多时才滑过去。
 *
 * 只是示意，海拔另有文字，所以不给读屏。
 */
@Composable
internal fun AltitudePeak(altitudeMeters: Double?, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val target by rememberUpdatedState(PeakGeometry.spot(altitudeMeters))
    val present = target != null
    val spot = remember { Animatable(target ?: PeakGeometry.SEA_LEVEL) }
    val mark = remember { Animatable(if (present) 1f else 0f) }
    LaunchedEffect(present, motion) {
        if (!present) {
            mark.animateTo(0f, motion.valueOut())
            return@LaunchedEffect
        }
        target?.let { spot.snapTo(it) }
        mark.animateTo(1f, motion.control())
    }
    LaunchedEffect(motion) {
        snapshotFlow { target }.filterNotNull().collectLatest { to ->
            if (mark.value > 0f && abs(to - spot.value) > JUMP) spot.animateTo(to, motion.control()) else spot.snapTo(to)
        }
    }
    val water = Category.POSITION.color.container.copy(alpha = 0.66f)
    val mountain = remember { Path() }
    val snow = remember { Path() }
    Canvas(modifier.clearAndSetSemantics { }) {
        val w = size.width
        val h = size.height
        val peakX = w * 0.60f
        val left = -w * 0.02f
        val right = w * 1.14f
        mountain.rewind()
        mountain.moveTo(left, h)
        mountain.lineTo(peakX + (left - peakX) * ROUND, h * ROUND)
        mountain.quadraticTo(peakX, 0f, peakX + (right - peakX) * ROUND, h * ROUND)
        mountain.lineTo(right, h)
        mountain.close()
        drawPath(mountain, colors.inkFill)

        // 雪线：中间两道往下的尖角
        val line = h * 0.30f
        val tooth = w * 0.06f
        snow.rewind()
        snow.moveTo(0f, 0f)
        snow.lineTo(w, 0f)
        snow.lineTo(w, line)
        snow.lineTo(peakX + tooth * 2f, line)
        snow.lineTo(peakX + tooth * 0.9f, line + tooth * 0.7f)
        snow.lineTo(peakX, line - tooth * 0.1f)
        snow.lineTo(peakX - tooth * 0.9f, line + tooth * 0.7f)
        snow.lineTo(peakX - tooth * 2f, line)
        snow.lineTo(0f, line)
        snow.close()
        clipPath(mountain) { drawPath(snow, colors.card) }

        // 水盖在山脚上，水下的山看着淡一些
        val surface = h * (1f - PeakGeometry.SEA_LEVEL)
        drawRect(water, Offset(0f, surface), Size(w, h - surface))
        drawLine(colors.card, Offset(0f, surface), Offset(w, surface), 2.dp.toPx())

        val scale = mark.value
        if (scale > 0f) {
            val at = Offset(left + (peakX - left) * spot.value, h * (1f - spot.value))
            drawCircle(colors.ink, 11.dp.toPx() * scale, at)
            drawCircle(colors.card, 6.dp.toPx() * scale, at)
        }
    }
}

/** 山尖磨圆的一截占山高的多少。 */
private const val ROUND = 0.06f

/** 圆点一次要挪这么远（占山高）才滑过去。 */
private const val JUMP = 0.02f
