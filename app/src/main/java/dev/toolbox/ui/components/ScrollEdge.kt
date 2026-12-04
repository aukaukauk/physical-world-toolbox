package dev.toolbox.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp

/**
 * 滚动区顶边的柔和过渡（类似 iOS 的 scroll edge）：内容往上滚时，不在滚动区的上边缘被一条直线切掉，
 * 而是在最上面 [ScrollEdge.FadeHeight]（24 dp）里渐渐淡进底色，到边缘处完全看不见。
 *
 * - **静止在顶部时什么也不画**，页面和没加这个修饰符时一模一样。
 * - 往上滚的头 [ScrollEdge.Ramp]（12 dp）里过渡带从无到有，跟着滚动距离走（不是按时间的动画，减少动态效果时也一样），
 *   滚回顶部时又消失。12 dp 不超过工具页内容离顶栏的距离（块间距 12 / 14），所以内容碰到上边缘时过渡带已经是满的。
 * - 过渡带的浓淡按 smoothstep 曲线：上边缘全是底色，往下逐渐透明，两头都平缓，看不出起止线。
 *
 * 做法是在内容上面盖一条从 [color] 到透明的竖向渐变，不开离屏图层做透明度遮罩：用到它的地方滚动区后面都是一整块纯色
 * （页面底色、说明卡的 inkFill），盖一层同色渐变和把内容按透明度淡掉算出来的像素完全一样（浮动按钮的淡阴影也一样），
 * 但每帧只多画一个矩形；离屏遮罩要把整个滚动区先画进一张屏幕大小的缓冲再合成，120 Hz 下每帧多一遍整屏填充，
 * 还要把相机预览（TextureView）和图表也画进那张缓冲里。
 *
 * 用法：放在滚动修饰符（`verticalScroll`）外面、或者 `LazyColumn` 自己的 modifier 上，并且在避让状态栏之类的内边距之后：
 * 过渡带从这个修饰符的上边缘画起。[color] 必须是滚动区后面的底色，不然看得出一条色带。
 * 滚动位置只在绘制阶段读：滚动时不重组，只重画这一条渐变。
 *
 * ```
 * val scroll = rememberScrollState()
 * Column(Modifier.fillMaxSize().scrollEdgeFade(scroll, ToolboxTheme.colors.background).verticalScroll(scroll)) { … }
 * ```
 *
 * 已经用上的：[ToolScaffold]（工具页、数据源页、分类页）、首页列表（状态栏下面那条线）、[InfoSheet] 的内部滚动，
 * 以及频闪的确认卡、声级计的校准卡。
 *
 * @param state [ScrollState] 或 [LazyListState]；别的可滚动状态只按「是否已经往下滚过」开关，没有渐入。
 */
fun Modifier.scrollEdgeFade(state: ScrollableState, color: Color): Modifier =
    this then ScrollEdgeFadeElement(state, color)

/** 过渡带的尺寸和曲线。纯函数部分有单元测试。 */
internal object ScrollEdge {
    /** 过渡带高度：从滚动区上边缘（完全是底色）到内容完全不透明。 */
    val FadeHeight = 24.dp

    /** 滚动多远以后过渡带到满浓度。 */
    val Ramp = 12.dp

    /** 渐变取几个点：smoothstep 用 9 个点（每 1/8 一个）折线近似，肉眼看不出折角。 */
    private const val STOPS = 9

    /** 过渡带的浓度：没滚动（或顶部回弹拉伸）时 0，滚过 [rampPx] 以后 1，中间按距离线性增加。 */
    fun strength(scrolledPx: Float, rampPx: Float): Float = when {
        scrolledPx <= 0f -> 0f
        rampPx <= 0f -> 1f
        else -> (scrolledPx / rampPx).coerceIn(0f, 1f)
    }

    /** 过渡带里离上边缘 [fraction]（0–1）处底色的不透明度：上边缘 1，下边缘 0，中间 smoothstep。 */
    fun opacityAt(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return 1f - t * t * (3f - 2f * t)
    }

    /** 竖向渐变的色标：同一个颜色，不透明度按 [opacityAt] 从 1 降到 0。 */
    fun colorStops(color: Color): Array<Pair<Float, Color>> = Array(STOPS) { i ->
        val f = i / (STOPS - 1f)
        f to color.copy(alpha = color.alpha * opacityAt(f))
    }
}

/** 已经往下滚了多少像素。懒加载列表滚过第一项以后算无穷远（过渡带一定是满的）。在绘制阶段调用。 */
private fun ScrollableState.scrolledPx(): Float = when (this) {
    is ScrollState -> value.toFloat()
    is LazyListState -> if (firstVisibleItemIndex > 0) Float.POSITIVE_INFINITY else firstVisibleItemScrollOffset.toFloat()
    else -> if (canScrollBackward) Float.POSITIVE_INFINITY else 0f
}

private data class ScrollEdgeFadeElement(
    val state: ScrollableState,
    val color: Color,
) : ModifierNodeElement<ScrollEdgeFadeNode>() {
    override fun create() = ScrollEdgeFadeNode(state, color)

    override fun update(node: ScrollEdgeFadeNode) {
        node.state = state
        node.color = color
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "scrollEdgeFade"
        properties["state"] = state
        properties["color"] = color
    }
}

private class ScrollEdgeFadeNode(
    var state: ScrollableState,
    var color: Color,
) : Modifier.Node(), DrawModifierNode {

    // 渐变按颜色和高度缓存，滚动时不重新建
    private var brush: Brush? = null
    private var brushColor = Color.Unspecified
    private var brushHeight = 0f

    override fun ContentDrawScope.draw() {
        drawContent()
        // 在这里读滚动位置：滚动只让这一层重画，不重组
        val strength = ScrollEdge.strength(state.scrolledPx(), ScrollEdge.Ramp.toPx())
        if (strength <= 0f) return
        val height = ScrollEdge.FadeHeight.toPx().coerceAtMost(size.height)
        if (height <= 0f) return
        drawRect(brush(height), size = Size(size.width, height), alpha = strength)
    }

    private fun brush(height: Float): Brush {
        val cached = brush
        if (cached != null && brushColor == color && brushHeight == height) return cached
        return Brush.verticalGradient(*ScrollEdge.colorStops(color), startY = 0f, endY = height).also {
            brush = it
            brushColor = color
            brushHeight = height
        }
    }
}
