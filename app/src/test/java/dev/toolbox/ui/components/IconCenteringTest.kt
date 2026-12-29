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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 每个图标画出来的部分（算上线宽）都在画布正中。图标到处都是按画布居中摆的（圆点里、按钮里、文字旁边），
 * 图形在画布里偏了，摆出来就是偏的。偏了的在 `icon(…, dx = , dy = )` 里挪回来，不用改每一个坐标。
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

    @Test
    fun `every icon is drawn in the middle of its canvas`() {
        // 陀螺仪按圆心对准：中心那个点偏了比箭头两边留空不等更显眼
        val off = (icons - SourceIcons.Gyroscope).mapNotNull { icon ->
            val b = bounds(icon)
            val dx = icon.viewportWidth / 2 - (b.left + b.right) / 2
            val dy = icon.viewportHeight / 2 - (b.top + b.bottom) / 2
            if (max(abs(dx), abs(dy)) <= TOLERANCE * icon.viewportWidth) null
            else String.format(Locale.ROOT, "%s: dx %+.2f, dy %+.2f", icon.name, dx, dy)
        }
        assertEquals("move these by", "", off.joinToString("\n"))
    }

    private class Bounds {
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE

        fun add(x: Float, y: Float, r: Float) {
            left = min(left, x - r)
            right = max(right, x + r)
            top = min(top, y - r)
            bottom = max(bottom, y + r)
        }
    }

    private fun bounds(icon: ImageVector) = Bounds().also { collect(icon.root, 0f, 0f, it) }

    private fun collect(group: VectorGroup, x: Float, y: Float, out: Bounds) {
        val gx = x + group.translationX
        val gy = y + group.translationY
        for (node in group) {
            when (node) {
                is VectorGroup -> collect(node, gx, gy, out)
                // 线条都是圆头圆角，往外各半个线宽
                is VectorPath -> points(node.pathData) { px, py ->
                    out.add(gx + px, gy + py, if (node.stroke == null) 0f else node.strokeLineWidth / 2)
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

        /** 允许差画布的 0.3%：24 dp 的图标上不到 0.1 dp。 */
        const val TOLERANCE = 0.003f
    }
}
