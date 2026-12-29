package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 七个分类的静态线条图标（v2 稿的首页分类色块、分类页头部），代替 v0.0.1 首页色块上的循环小图形。
 * 画布 36 × 36、线宽 3.6，和原型一致；首页色块按 36 dp 显示（设备本体的矮色块 28 dp），分类页头部 52 dp。
 * 用 `Icon(CategoryIcons.Light, null, tint = ToolboxTheme.colors.ink)`；装饰图形，没有读屏文字。
 *
 * 位置图标的针头圆孔在原型里是用分类色填的小圆，这里画成镂空，放在任何底色上都对。
 * 页面里按分类取图标用 `Category.icon`（`ui/CategoryStyle.kt`）。
 */
object CategoryIcons {
    /** 光学：实心太阳加四根短光线。 */
    val Light: ImageVector by lazy {
        icon("CategoryLight", 36f) {
            fill { circle(18f, 18f, 7f) }
            stroke(3.6f) {
                moveTo(18f, 4f); lineTo(18f, 6.5f)
                moveTo(18f, 29.5f); lineTo(18f, 32f)
                moveTo(4f, 18f); lineTo(6.5f, 18f)
                moveTo(29.5f, 18f); lineTo(32f, 18f)
            }
        }
    }

    /** 声学：三根高低不同的竖条。 */
    val Sound: ImageVector by lazy {
        icon("CategorySound", 36f) {
            stroke(3.6f) {
                moveTo(9f, 14f); lineTo(9f, 22f)
                moveTo(18f, 7f); lineTo(18f, 29f)
                moveTo(27f, 12f); lineTo(27f, 24f)
            }
        }
    }

    /** 惯性：实心圆点，左右两道弧。 */
    val Motion: ImageVector by lazy {
        icon("CategoryMotion", 36f) {
            fill { circle(18f, 18f, 5.5f) }
            stroke(3.6f) {
                moveTo(8.5f, 10f)
                arcTo(11.5f, 11.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, x1 = 8.5f, y1 = 26f)
                moveTo(27.5f, 10f)
                arcTo(11.5f, 11.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 27.5f, y1 = 26f)
            }
        }
    }

    /** 定位：实心定位针，针头镂空一个圆孔。 */
    val Position: ImageVector by lazy {
        icon("CategoryPosition", 36f, dy = -0.5f) {
            fillEvenOdd {
                moveTo(18f, 32.5f)
                curveTo(18f, 32.5f, 7.5f, 22.9f, 7.5f, 15f)
                arcTo(10.5f, 10.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 28.5f, y1 = 15f)
                curveTo(28.5f, 22.9f, 18f, 32.5f, 18f, 32.5f)
                close()
                circle(18f, 15f, 4f)
            }
        }
    }

    /** 射频：一个点加两道弧。 */
    val Wireless: ImageVector by lazy {
        icon("CategoryWireless", 36f, dy = 0.23f) {
            fill { circle(18f, 27f, 3.2f) }
            stroke(3.6f) {
                moveTo(11.6f, 20.6f)
                arcTo(9f, 9f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 24.4f, y1 = 20.6f)
                moveTo(6f, 15f)
                arcTo(17f, 17f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 30f, y1 = 15f)
            }
        }
    }

    /**
     * 综合：上面一个三角，下面一个圆角方块、一个实心圆点，几样不同的形状放在一起表示杂项。
     * 不用田字格：底部导航的「工具」页签已经是四个方块。按两行两列排，每格算上线宽约 12.6，格间 2.8，外沿在 4–32 之间。
     */
    val Other: ImageVector by lazy {
        icon("CategoryOther", 36f, dx = 0.54f, dy = -1.01f) {
            stroke(3.6f) {
                moveTo(18f, 5.8f)
                lineTo(23.2f, 14.8f)
                lineTo(12.8f, 14.8f)
                close()
                roundRect(5.8f, 21.2f, 9f, 9f, 2.5f)
            }
            fill { circle(25.7f, 25.7f, 5.8f) }
        }
    }

    /** 设备本体：手机外框加底部圆点。 */
    val Device: ImageVector by lazy {
        icon("CategoryDevice", 36f) {
            stroke(3.6f) { roundRect(10.5f, 4f, 15f, 28f, 5.5f) }
            fill { circle(18f, 26f, 1.8f) }
        }
    }

    /** 按首页顺序列出：光学、声学、运动、位置、无线、其他、设备。 */
    val all: List<ImageVector> get() = listOf(Light, Sound, Motion, Position, Wireless, Other, Device)
}

@Preview(name = "分类图标", backgroundColor = 0xFFF4F2EE, showBackground = true, widthDp = 360)
@Composable
private fun CategoryIconsPreview() {
    ToolboxTheme(reducedMotion = true) {
        val cats = ToolboxTheme.categories.all
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CategoryIcons.all.forEachIndexed { i, icon ->
                    Box(
                        Modifier
                            .background(cats[i].container, ToolboxTheme.shapes.card)
                            .padding(10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(icon, null, tint = ToolboxTheme.colors.ink, modifier = Modifier.size(36.dp))
                    }
                }
            }
            Text("36 dp，线宽 3.6", style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
        }
    }
}
