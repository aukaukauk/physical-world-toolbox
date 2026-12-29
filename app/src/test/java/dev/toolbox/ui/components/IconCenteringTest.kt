package dev.toolbox.ui.components

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import dev.toolbox.feature.barcode.CodeKind
import dev.toolbox.feature.barcode.glyph
import dev.toolbox.feature.checkup.HardwareIcons
import dev.toolbox.feature.usb.TerminalIcons
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 每个图标看上去都在画布正中。图标到处都是按画布居中摆的（圆点里、按钮里、文字旁边），图形在画布里偏了，摆出来就是偏的。
 *
 * 看上去的正中，取外框中心和外接圆中心的中点：多数图标放在圆点里，眼睛比的是到圆边的距离，只按外框的话，
 * 一头开口的（气压计的表盘弧、磁力计的 U 形）会偏；只按外接圆的话又偏过了头。大多数图标两个中心是同一处。
 * 偏了的在 `icon(…, dx = , dy = )` 里挪回来，不用改每一个坐标。
 */
class IconCenteringTest {

    private val icons: List<ImageVector> =
        CategoryIcons.all + SourceIcons.all.map { it.second } +
            with(ToolboxIcons) {
                listOf(
                    Back, Search, Settings, Info, Close, Plus, Minus, NavTools, NavSources, NavRecords,
                    Export, Trash, Rotate, Bolt, Paste, Phone,
                )
            } +
            with(HardwareIcons) { listOf(Speaker, Vibrator, Camera, LaserRange, Nfc, Infrared, Usb, WifiRange) } +
            CodeKind.entries.map { it.glyph } + TerminalIcons.Expand + TerminalIcons.Shrink

    /** 按外框居中就好看，往外接圆那边挪反而歪的：箭头、放大镜的柄、两边的折线把外接圆带偏了。 */
    private val byBox = with(ToolboxIcons) { listOf(Back, Search, Rotate) } + HardwareIcons.Vibrator

    @Test
    fun `every icon looks centred on its canvas`() {
        // 陀螺仪按圆心对准：中心那个点偏了比箭头两边留空不等更显眼
        val off = (icons - SourceIcons.Gyroscope).mapNotNull { icon ->
            val dots = dots(icon)
            val boxX = (dots.minOf { it.x - it.r } + dots.maxOf { it.x + it.r }) / 2
            val boxY = (dots.minOf { it.y - it.r } + dots.maxOf { it.y + it.r }) / 2
            val (roundX, roundY) = if (icon in byBox) boxX to boxY else circleCentre(dots)
            val dx = icon.viewportWidth / 2 - (boxX + roundX) / 2
            val dy = icon.viewportHeight / 2 - (boxY + roundY) / 2
            val now = icon.root.first() as VectorGroup
            if (max(abs(dx), abs(dy)) <= TOLERANCE * icon.viewportWidth) null
            else String.format(Locale.ROOT, "%s: dx %+.2f, dy %+.2f", icon.name, now.translationX + dx, now.translationY + dy)
        }
        assertEquals("these want", "", off.joinToString("\n"))
    }

    /** 路径上的一点，[r] 是线宽的一半。 */
    private class Dot(val x: Float, val y: Float, val r: Float)

    /** 外接圆的圆心：每次朝最远的一点挪一点，越挪越少。 */
    private fun circleCentre(dots: List<Dot>): Pair<Float, Float> {
        var x = dots.first().x
        var y = dots.first().y
        for (i in 1..ROUNDS) {
            val far = dots.maxBy { hypot(it.x - x, it.y - y) + it.r }
            val d = hypot(far.x - x, far.y - y)
            // 目标是这一点的外缘，不是线的中心
            val step = (d + far.r) / d / (i + 1)
            x += (far.x - x) * step
            y += (far.y - y) * step
        }
        return x to y
    }

    private fun dots(icon: ImageVector): List<Dot> = ArrayList<Dot>().also { collect(icon.root, 0f, 0f, it) }

    private fun collect(group: VectorGroup, x: Float, y: Float, out: MutableList<Dot>) {
        val gx = x + group.translationX
        val gy = y + group.translationY
        for (node in group) {
            when (node) {
                is VectorGroup -> collect(node, gx, gy, out)
                // 线条都是圆头圆角，往外各半个线宽
                is VectorPath -> points(node.pathData) { px, py ->
                    out += Dot(gx + px, gy + py, if (node.stroke == null) 0f else node.strokeLineWidth / 2)
                }
            }
        }
    }

    /** 沿路径取点：直线取两头，弧线和曲线取一串。只认图标里用到的几种。 */
    private fun points(path: List<PathNode>, add: (Float, Float) -> Unit) {
        var x = 0f
        var y = 0f
        for (node in path) {
            when (node) {
                is PathNode.MoveTo -> { x = node.x; y = node.y }
                is PathNode.LineTo -> { x = node.x; y = node.y }
                is PathNode.CurveTo -> {
                    for (i in 0..STEPS) {
                        val t = i / STEPS.toFloat()
                        val u = 1 - t
                        add(
                            u * u * u * x + 3 * u * u * t * node.x1 + 3 * u * t * t * node.x2 + t * t * t * node.x3,
                            u * u * u * y + 3 * u * u * t * node.y1 + 3 * u * t * t * node.y2 + t * t * t * node.y3,
                        )
                    }
                    x = node.x3
                    y = node.y3
                }
                is PathNode.ArcTo -> {
                    arc(x, y, node, add)
                    x = node.arcStartX
                    y = node.arcStartY
                }
                PathNode.Close -> continue
                else -> error("unexpected $node")
            }
            add(x, y)
        }
    }

    /** SVG 的椭圆弧（不带旋转）：先由两个端点求圆心，再按角度取点。 */
    private fun arc(x0: Float, y0: Float, arc: PathNode.ArcTo, add: (Float, Float) -> Unit) {
        var rx = arc.horizontalEllipseRadius.toDouble()
        var ry = arc.verticalEllipseRadius.toDouble()
        val dx = (x0 - arc.arcStartX) / 2.0
        val dy = (y0 - arc.arcStartY) / 2.0
        val reach = dx * dx / (rx * rx) + dy * dy / (ry * ry)
        if (reach > 1) {
            rx *= sqrt(reach)
            ry *= sqrt(reach)
        }
        val d = rx * rx * dy * dy + ry * ry * dx * dx
        val side = if (arc.isMoreThanHalf == arc.isPositiveArc) -1 else 1
        val k = side * sqrt(max(0.0, (rx * rx * ry * ry - d) / d))
        val cx = k * rx * dy / ry
        val cy = -k * ry * dx / rx
        val start = atan2((dy - cy) / ry, (dx - cx) / rx)
        var sweep = atan2((-dy - cy) / ry, (-dx - cx) / rx) - start
        if (arc.isPositiveArc && sweep < 0) sweep += 2 * Math.PI
        if (!arc.isPositiveArc && sweep > 0) sweep -= 2 * Math.PI
        val mx = cx + (x0 + arc.arcStartX) / 2.0
        val my = cy + (y0 + arc.arcStartY) / 2.0
        for (i in 0..STEPS) {
            val a = start + sweep * i / STEPS
            add((mx + rx * cos(a)).toFloat(), (my + ry * sin(a)).toFloat())
        }
    }

    private companion object {
        const val STEPS = 90
        const val ROUNDS = 3_000

        /** 允许差画布的 0.5%：24 dp 的图标上差 0.12 dp。 */
        const val TOLERANCE = 0.005f
    }
}
