package dev.toolbox.ui.components

import android.graphics.BlurMaskFilter
import android.util.LruCache
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativePaint
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

/** 浮动元素那一圈阴影的模糊半径：又宽又淡，像一团雾托着元素，而不是贴着边描一圈深色。 */
internal val FloatingHaloBlur = 19.dp

/** 浮动元素那一圈阴影的不透明度（乘在颜色上）；贴着直边的地方大约是它的一半，往外二十多 dp 淡到看不见。 */
internal const val FloatingHaloAlpha = 0.15f

/** 那一圈阴影在元素边界外面占的地方（再往外不到一个色阶），给 [haloRoom] 用。 */
internal val FloatingHaloRoom = 24.dp

/**
 * 浮在内容上方的元素（[ToolScaffold] 底部的操作按钮和录制状态条、首页的浮动导航栏）的阴影：光从屏幕正前方照下来，
 * 影子不往任何方向偏，沿着 [shape] 四周均匀地晕开一圈（[FloatingHaloBlur]，[color] 乘 [FloatingHaloAlpha]）。
 *
 * 不用系统的高度阴影（`Modifier.shadow`、`shadowElevation`）：那种的光源在屏幕上方，影子往下偏，底边重、顶边几乎没有。
 *
 * 画在这个元素后面、它的边界外面：写在 `clip` 和背景之前，父级不能裁剪。
 * 包在会淡入淡出或裁剪内容的容器里（`AnimatedVisibility`、`AnimatedContent`）时，容器要用 [haloRoom] 留出这一圈。
 *
 * @param enabled 为 false 时什么都不做（按钮放在页面内容里、不是浮着的时候）。
 */
internal fun Modifier.floatingHalo(shape: Shape, color: Color, enabled: Boolean = true): Modifier =
    floatingHalo(color, enabled) { shape }

/**
 * 形状会变的版本（主按钮的圆角变形）：[shape] 在绘制阶段读，里面读的状态变了只重画这一圈，不重组。
 */
internal fun Modifier.floatingHalo(color: Color, enabled: Boolean = true, shape: () -> Shape): Modifier =
    if (!enabled) {
        this
    } else {
        drawWithCache {
            val outline = haloOutline(shape(), size, layoutDirection, this)
            val paint = Paint().apply {
                this.color = color.copy(alpha = color.alpha * FloatingHaloAlpha)
                nativePaint.maskFilter = BlurMaskFilter(FloatingHaloBlur.toPx(), BlurMaskFilter.Blur.NORMAL)
            }
            onDrawBehind { drawIntoCanvas { it.drawOutline(outline, paint) } }
        }
    }

private data class HaloKey(val shape: Shape, val size: Size, val direction: LayoutDirection, val density: Float, val fontScale: Float)

private val haloOutlines = LruCache<HaloKey, Outline>(16)

/**
 * [shape] 的轮廓，一样的只建一份，各页共用。
 *
 * 系统把算好的模糊阴影留在显存里，按路径这个对象认，不看形状：每开一页建一条新路径，就多留一张一两兆的图，
 * 要攒到上百兆才会清。只在主线程用。
 */
private fun haloOutline(shape: Shape, size: Size, direction: LayoutDirection, density: Density): Outline {
    val key = HaloKey(shape, size, direction, density.density, density.fontScale)
    return haloOutlines[key] ?: shape.createOutline(size, direction, density).also { haloOutlines.put(key, it) }
}

/**
 * 给里面有浮动元素、自己又会淡入淡出或裁剪内容的容器（`AnimatedVisibility`、`AnimatedContent`）用。
 *
 * 淡入淡出时这一层先画进一块和容器一样大的离屏缓冲，展开、收起时内容裁到容器的边界：浮动元素边界外面的那圈阴影
 * （[floatingHalo]）在过渡中会被裁掉，过渡完才突然出现。加上这个以后，容器对外报告的尺寸和位置不变，实际的边界向左右各多出
 * [horizontal]、向上多出 [FloatingHaloRoom]，阴影落在边界里面。里面的内容用 [insideHaloRoom] 留出同样的一圈，位置就和不加时一样。
 *
 * 下边不用留：浮动元素下面要么是别的浮动元素（盖住），要么是容器自己的留白。
 */
internal fun Modifier.haloRoom(horizontal: Dp = FloatingHaloRoom): Modifier =
    layout { measurable, constraints ->
        val h = horizontal.roundToPx()
        val t = FloatingHaloRoom.roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = 2 * h, vertical = t))
        layout((placeable.width - 2 * h).coerceAtLeast(0), (placeable.height - t).coerceAtLeast(0)) {
            placeable.place(-h, -t)
        }
    }

/** 配 [haloRoom]：容器里面的内容留出同样的一圈。 */
internal fun Modifier.insideHaloRoom(horizontal: Dp = FloatingHaloRoom): Modifier =
    padding(start = horizontal, top = FloatingHaloRoom, end = horizontal)
