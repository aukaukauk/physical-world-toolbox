package dev.toolbox.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 界面图标，照原型里的 SVG 画成矢量，不依赖图标库。
 * 画布 24 × 24，线条颜色写死为黑色，实际颜色由 `Icon(tint = …)` 决定。
 * 原型里按 22 dp 显示。
 */
object ToolboxIcons {
    /** 返回：`M15 5 l-7 7 7 7`，线宽 2.6。 */
    val Back: ImageVector by lazy {
        icon("Back") {
            stroke(2.6f) {
                moveTo(15f, 5f)
                lineTo(8f, 12f)
                lineTo(15f, 19f)
            }
        }
    }

    /** 搜索：半径 7 的圆加右下的柄，线宽 2.4。 */
    val Search: ImageVector by lazy {
        icon("Search") {
            stroke(2.4f) {
                // 圆心 (11, 11)，半径 7，用两段弧画整圆
                moveTo(18f, 11f)
                arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 4f, y1 = 11f)
                arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 18f, y1 = 11f)
                close()
                moveTo(16.5f, 16.5f)
                lineTo(21f, 21f)
            }
        }
    }

    /** 说明卡按钮的「i」。原型用的是粗体字母，这里画成圆点加竖线，不随系统字号变化。 */
    val Info: ImageVector by lazy {
        icon("Info") {
            fill {
                // 圆点：圆心 (12, 6.2)，半径 1.9
                moveTo(13.9f, 6.2f)
                arcTo(1.9f, 1.9f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 10.1f, y1 = 6.2f)
                arcTo(1.9f, 1.9f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 13.9f, y1 = 6.2f)
                close()
            }
            stroke(3.2f) {
                moveTo(12f, 10.6f)
                lineTo(12f, 18.2f)
            }
        }
    }

    /** 关闭：原型是「×」字符，这里画成两条交叉线。 */
    val Close: ImageVector by lazy {
        icon("Close") {
            stroke(2.6f) {
                moveTo(7.5f, 7.5f)
                lineTo(16.5f, 16.5f)
                moveTo(16.5f, 7.5f)
                lineTo(7.5f, 16.5f)
            }
        }
    }
}

private class IconScope(val builder: ImageVector.Builder) {
    fun stroke(width: Float, block: PathBuilder.() -> Unit) {
        builder.path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )
    }

    fun fill(block: PathBuilder.() -> Unit) {
        builder.path(fill = SolidColor(Color.Black), pathBuilder = block)
    }
}

private fun icon(name: String, block: IconScope.() -> Unit): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )
    IconScope(builder).block()
    return builder.build()
}
