package dev.toolbox.feature.altitude

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.drawPositionMark
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.abs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

/**
 * 一座从海里升起的雪顶山，圆点标出 [altitudeMeters] 在海平面和珠峰之间的什么高度（[PeakGeometry]），海拔为负时在水下。
 * 山画满整个区域，左右和底边贴边；白线是海平面，下面的山颜色变淡。
 * 还没有海拔时只有山；有了以后圆点长出来。平时圆点直接跟着读数，校准让海拔一下差很多时才滑过去。
 *
 * 山画好就不再动，圆点自己一层、只挪位置：海拔在跳时重画的只有圆点那一小块。
 *
 * 放在四边都留了 [edge] 的主读数区里，往左右和下面伸出去正好贴边，底下两个角自己盖圆。主读数区要是按圆角裁，
 * 里面的数字每跳一次都得重做一张和它一样大的蒙版。
 *
 * 只是示意，海拔另有文字，所以不给读屏。
 *
 * @param height 山有多高，算上伸到主读数区留白里的那一截。
 */
@Composable
internal fun AltitudePeak(altitudeMeters: () -> Double?, height: Dp, edge: Dp, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val present by rememberStructure(altitudeMeters) { PeakGeometry.spot(altitudeMeters()) != null }
    // 组合里只取一次初值，之后由下面的协程跟着读数走
    val spot = remember { Animatable(Snapshot.withoutReadObservation { PeakGeometry.spot(altitudeMeters()) } ?: PeakGeometry.SEA_LEVEL) }
    val mark = remember { Animatable(if (present) 1f else 0f) }
    LaunchedEffect(present, motion) {
        if (!present) {
            mark.animateTo(0f, motion.valueOut())
            return@LaunchedEffect
        }
        PeakGeometry.spot(altitudeMeters())?.let { spot.snapTo(it) }
        mark.animateTo(1f, motion.control())
    }
    LaunchedEffect(altitudeMeters, motion) {
        snapshotFlow { PeakGeometry.spot(altitudeMeters()) }.filterNotNull().collectLatest { to ->
            val step = abs(to - spot.value)
            when {
                mark.value > 0f && step > JUMP -> spot.animateTo(to, motion.control())
                step > STILL -> spot.snapTo(to)
            }
        }
    }
    Layout(
        content = {
            PeakScene()
            Spacer(Modifier.size(MARK_BOX).drawBehind { drawPositionMark(colors, center) })
        },
        modifier = modifier.clearAndSetSemantics { },
    ) { (scene, dot), constraints ->
        val out = edge.roundToPx()
        val width = constraints.maxWidth
        val full = scene.measure(Constraints.fixed(width + out * 2, height.roundToPx()))
        val point = dot.measure(Constraints())
        layout(width, full.height - out) {
            full.place(-out, 0)
            point.placeWithLayer(0, 0) {
                val left = -full.width * LEFT_OUT
                translationX = left + (full.width * PEAK_X - left) * spot.value - out - point.width / 2f
                translationY = full.height * (1f - spot.value) - point.height / 2f
                val scale = mark.value
                scaleX = scale
                scaleY = scale
                alpha = if (scale > 0f) 1f else 0f
            }
        }
    }
}

/** 山、雪线、水和海平面。 */
@Composable
private fun PeakScene() {
    val colors = ToolboxTheme.colors
    val panel = ToolboxTheme.shapes.panel
    // 上面两个角在主读数区中间，不用盖
    val shape = remember(panel) { panel.copy(topStart = CornerSize(0.dp), topEnd = CornerSize(0.dp)) }
    val corners = remember { SmoothCornerCovers() }
    val water = Category.POSITION.color.container.copy(alpha = 0.66f)
    Spacer(
        Modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val peakX = w * PEAK_X
            val left = -w * LEFT_OUT
            val right = w * 1.14f
            val mountain = Path().apply {
                moveTo(left, h)
                lineTo(peakX + (left - peakX) * ROUND, h * ROUND)
                quadraticTo(peakX, 0f, peakX + (right - peakX) * ROUND, h * ROUND)
                lineTo(right, h)
                close()
            }

            // 雪线：中间两道往下的尖角
            val line = h * 0.30f
            val tooth = w * 0.06f
            val snow = Path().apply {
                moveTo(0f, 0f)
                lineTo(w, 0f)
                lineTo(w, line)
                lineTo(peakX + tooth * 2f, line)
                lineTo(peakX + tooth * 0.9f, line + tooth * 0.7f)
                lineTo(peakX, line - tooth * 0.1f)
                lineTo(peakX - tooth * 0.9f, line + tooth * 0.7f)
                lineTo(peakX - tooth * 2f, line)
                lineTo(0f, line)
                close()
            }
            val surface = h * (1f - PeakGeometry.SEA_LEVEL)
            val sea = 2.dp.toPx()
            onDrawBehind {
                clipRect {
                    drawPath(mountain, colors.inkFill)
                    clipPath(mountain) { drawPath(snow, colors.card) }
                    // 水盖在山脚上，水下的山看着淡一些
                    drawRect(water, Offset(0f, surface), Size(w, h - surface))
                    drawLine(colors.card, Offset(0f, surface), Offset(w, surface), sea)
                }
                corners.draw(this, shape, colors.background)
            }
        },
    )
}

/** 山尖在整个宽度的几成处；左边的山脚伸出去多少（占宽度）。 */
private const val PEAK_X = 0.60f
private const val LEFT_OUT = 0.02f

/** 山尖磨圆的一截占山高的多少。 */
private const val ROUND = 0.06f

/** 圆点一次要挪这么远（占山高）才滑过去。 */
private const val JUMP = 0.02f

/** 挪不到这么远（五分之一个像素上下）的不动：海拔的最后一位一直在跳，圆点跟着重画也看不出来。 */
private const val STILL = 0.00025f

/** 放圆点的格子，比圆点大一圈。 */
private val MARK_BOX = 24.dp
