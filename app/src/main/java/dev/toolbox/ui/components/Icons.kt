package dev.toolbox.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.group
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * 界面图标，照原型里的 SVG 画成矢量，不依赖图标库。
 * 画布 24 × 24，线条颜色写死为黑色，实际颜色由 `Icon(tint = …)` 决定。
 * 原型里按 22 dp 显示（底部导航 20 dp）。
 *
 * 分类图标见 [CategoryIcons]，数据源图标见 [SourceIcons]。
 */
object ToolboxIcons {
    /** 返回：`M15 5 l-7 7 7 7`，线宽 2.6。 */
    val Back: ImageVector by lazy {
        icon("Back", dx = 0.5f) {
            stroke(2.6f) {
                moveTo(15f, 5f)
                lineTo(8f, 12f)
                lineTo(15f, 19f)
            }
        }
    }

    /** 搜索：半径 7 的圆加右下的柄，线宽 2.4。 */
    val Search: ImageVector by lazy {
        icon("Search", dx = -0.5f, dy = -0.5f) {
            stroke(2.4f) {
                circle(11f, 11f, 7f)
                moveTo(16.5f, 16.5f)
                lineTo(21f, 21f)
            }
        }
    }

    /**
     * 设置：八齿齿轮加中间的圆孔，线宽 2.2。齿的四个角按角度算出来：每个齿占 45°，齿根半径 7.3、齿顶半径 9.6，
     * 齿根在齿中线两侧 13°、齿顶在两侧 8°。
     */
    val Settings: ImageVector by lazy {
        icon("Settings") {
            stroke(2.2f) {
                var first = true
                for (tooth in 0 until 8) {
                    for ((offset, radius) in GearCorners) {
                        val angle = Math.toRadians(tooth * 45.0 + offset)
                        val x = (12 + radius * cos(angle)).toFloat()
                        val y = (12 + radius * sin(angle)).toFloat()
                        if (first) moveTo(x, y) else lineTo(x, y)
                        first = false
                    }
                }
                close()
            }
            stroke(2.2f) { circle(12f, 12f, 2.8f) }
        }
    }

    /** 说明卡按钮的「i」。原型用的是粗体字母，这里画成圆点加竖线，不随系统字号变化。 */
    val Info: ImageVector by lazy {
        icon("Info") {
            fill { circle(12f, 6.2f, 1.9f) }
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

    /** 加：原型是 28 px 粗体「+」字符，这里画成线宽 2.8 的十字，步进器按钮用。 */
    val Plus: ImageVector by lazy {
        icon("Plus") {
            stroke(2.8f) {
                moveTo(12f, 5.5f)
                lineTo(12f, 18.5f)
                moveTo(5.5f, 12f)
                lineTo(18.5f, 12f)
            }
        }
    }

    /** 减：和 [Plus] 同宽的一横。 */
    val Minus: ImageVector by lazy {
        icon("Minus") {
            stroke(2.8f) {
                moveTo(5.5f, 12f)
                lineTo(18.5f, 12f)
            }
        }
    }

    /** 底部导航「工具」：2 × 2 的圆角方块，线宽 2.4。 */
    val NavTools: ImageVector by lazy {
        icon("NavTools") {
            stroke(2.4f) {
                roundRect(4f, 4f, 7f, 7f, 2f)
                roundRect(13f, 4f, 7f, 7f, 2f)
                roundRect(4f, 13f, 7f, 7f, 2f)
                roundRect(13f, 13f, 7f, 7f, 2f)
            }
        }
    }

    /** 底部导航「数据源」：一段脉冲波形 `M3 12h3l3-7 5 14 3-7h4`。 */
    val NavSources: ImageVector by lazy {
        icon("NavSources") {
            stroke(2.4f) {
                moveTo(3f, 12f)
                lineTo(6f, 12f)
                lineTo(9f, 5f)
                lineTo(14f, 19f)
                lineTo(17f, 12f)
                lineTo(21f, 12f)
            }
        }
    }

    /** 底部导航「记录」：钟面，半径 8.5，指针 `M12 7.5V12l3 2`。 */
    val NavRecords: ImageVector by lazy {
        icon("NavRecords") {
            stroke(2.4f) {
                circle(12f, 12f, 8.5f)
                moveTo(12f, 7.5f)
                lineTo(12f, 12f)
                lineTo(15f, 14f)
            }
        }
    }

    /** 导出：向下的箭头落进托盘。原型的导出按钮只有文字，这个图标给空状态和以后的按钮用。 */
    val Export: ImageVector by lazy {
        icon("Export", dy = -0.32f) {
            stroke(2.4f) {
                moveTo(12f, 4f)
                lineTo(12f, 14f)
                moveTo(8f, 10f)
                lineTo(12f, 14f)
                lineTo(16f, 10f)
                moveTo(5f, 15f)
                lineTo(5f, 19f)
                lineTo(19f, 19f)
                lineTo(19f, 15f)
            }
        }
    }

    /** 垃圾桶：盖子、提手、往下略收的桶身和两道竖线。线宽 2.2，线多，比别的细一点。 */
    val Trash: ImageVector by lazy {
        icon("Trash") {
            stroke(2.2f) {
                moveTo(4.5f, 7f)
                lineTo(19.5f, 7f)
                moveTo(9.5f, 7f)
                lineTo(9.5f, 4.5f)
                lineTo(14.5f, 4.5f)
                lineTo(14.5f, 7f)
                moveTo(6.5f, 7f)
                lineTo(7.4f, 19.5f)
                lineTo(16.6f, 19.5f)
                lineTo(17.5f, 7f)
                moveTo(10.3f, 11f)
                lineTo(10.3f, 15.5f)
                moveTo(13.7f, 11f)
                lineTo(13.7f, 15.5f)
            }
        }
    }

    /** 旋转：顺时针绕大半圈的圆弧，右上角收在一个箭头上。线宽 2.4。 */
    val Rotate: ImageVector by lazy {
        icon("Rotate", dx = 0.26f, dy = 0.71f) {
            stroke(2.4f) {
                // 圆心 (12, 12)、半径 8：从 4 点钟方向顺时针经下、左、上，到 1 点半方向
                moveTo(19.5f, 14.7f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.7f, 6.4f)
                moveTo(18.4f, 2.6f)
                lineTo(18.4f, 7f)
                lineTo(14f, 7f)
            }
        }
    }

    /** 闪光灯：实心闪电，外面描一圈让尖角变圆。 */
    val Bolt: ImageVector by lazy {
        icon("Bolt", dx = 0.15f) {
            val bolt: PathBuilder.() -> Unit = {
                moveTo(13.8f, 2.2f)
                lineTo(4.8f, 13.8f)
                lineTo(11.1f, 13.8f)
                lineTo(9.6f, 21.8f)
                lineTo(19.2f, 9.9f)
                lineTo(12.6f, 9.9f)
                close()
            }
            fill(bolt)
            stroke(2f, bolt)
        }
    }

    /** 粘贴：剪贴板，空心的板子，上边一个实心夹子。 */
    val Paste: ImageVector by lazy {
        icon("Paste", dy = -0.52f) {
            stroke(2.2f) { roundRect(4.6f, 4.6f, 14.8f, 16.8f, 3.4f) }
            fill { roundRect(8f, 2f, 8f, 5.2f, 1.8f) }
        }
    }

    /** 手机屏幕：竖着的圆角外框，下边比上边厚一点。 */
    val Phone: ImageVector by lazy {
        icon("Phone") {
            fillEvenOdd {
                roundRect(4.8f, 0.9f, 14.4f, 22.2f, 3.6f)
                roundRect(7.8f, 3.6f, 8.4f, 15f, 1.5f)
            }
        }
    }
}

/** 齿轮一个齿的四个角：相对齿中线的角度（度）和半径。 */
private val GearCorners = listOf(-13.0 to 7.3, -8.0 to 9.6, 8.0 to 9.6, 13.0 to 7.3)

/** 构建图标用的小工具：线条 / 实心 / 镂空（偶奇填充）三种路径。 */
internal class IconScope(private val builder: ImageVector.Builder) {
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

    /** 偶奇填充：里面再画一个形状就是镂空（位置图标的针头圆孔），镂空处透出底色。 */
    fun fillEvenOdd(block: PathBuilder.() -> Unit) {
        builder.path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd, pathBuilder = block)
    }
}

/** 整圆：两段半圆弧。 */
internal fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx + r, cy)
    arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx - r, y1 = cy)
    arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx + r, y1 = cy)
    close()
}

/** 圆角矩形，对应 SVG 的 `<rect x y width height rx>`。 */
internal fun PathBuilder.roundRect(x: Float, y: Float, w: Float, h: Float, r: Float) {
    moveTo(x + r, y)
    lineTo(x + w - r, y)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = x + w, y1 = y + r)
    lineTo(x + w, y + h - r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = x + w - r, y1 = y + h)
    lineTo(x + r, y + h)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = x, y1 = y + h - r)
    lineTo(x, y + r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = x + r, y1 = y)
    close()
}

/** 椭圆。 */
internal fun PathBuilder.oval(cx: Float, cy: Float, rx: Float, ry: Float) {
    moveTo(cx + rx, cy)
    arcTo(rx, ry, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx - rx, y1 = cy)
    arcTo(rx, ry, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx + rx, y1 = cy)
    close()
}

/**
 * 新建一个 [viewport] × [viewport] 的图标，默认显示 24 dp。
 *
 * 图标处处按画布居中摆，所以图形看上去要在画布正中：按原稿坐标画出来偏了的，用 [dx]、[dy]（画布单位）整个挪回来。
 * `IconCenteringTest` 会检查。
 */
internal fun icon(name: String, viewport: Float = 24f, dx: Float = 0f, dy: Float = 0f, block: IconScope.() -> Unit): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = viewport,
        viewportHeight = viewport,
    )
    builder.group(translationX = dx, translationY = dy) { IconScope(this).block() }
    return builder.build()
}
