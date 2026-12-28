package dev.toolbox.ui.components

import android.graphics.BlendMode
import android.graphics.LinearGradient
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.IntState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CanvasHolder
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.graphics.blur.BlurStop
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 滚动区顶边的过渡：内容往上滚时，不在滚动区的上边缘被一条直线切掉，而是越往上越模糊、同时淡进底色，
 * 一点一点模糊但依稀可见，到边缘处完全看不见。
 *
 * - **静止在顶部时什么也不画**，页面和没加这个修饰符时一模一样。
 * - 往上滚的头 [ScrollEdge.Ramp]（12 dp）里过渡从无到有，跟着滚动距离走（不是按时间的动画，减少动态效果时也一样），
 *   滚回顶部时又消失。12 dp 不超过工具页内容离顶栏的距离（块间距 12 / 14），所以内容滚到顶栏下沿时过渡已经是满的。
 * - 模糊带：上面浮着顶栏时（[barPx]，工具页）是顶栏那一截再往下伸出 [ScrollEdge.BarOverhang]（12 dp），内容从返回按钮和标题后面滚过，
 *   到标题下面才完全清楚；没有顶栏时高 [ScrollEdge.FadeHeight]。
 *   带子下沿清晰，往上模糊慢慢起来、越往上越重（[ScrollEdge.blurAt]），最大半径是带高的 25%（[ScrollEdge.edgeRadiusPx]）；
 *   下沿 [ScrollEdge.FadeIn] 里模糊图再从无到有叠在原图上（[ScrollEdge.fadeInAt]），看不出模糊从哪一行开始。
 *   上面再盖一层底色，最上沿完全是底色，看不出滚动区的边。有顶栏时（[ScrollEdge.barVeilAt]）顶栏那一截里不低于 [ScrollEdge.TITLE_VEIL]，
 *   深色块滚到标题后面时标题照样看得清，到伸出的那一截才淡到 0；没有顶栏时按 [ScrollEdge.veilAt]。
 *   底色一路往上变浓、中间不停：停住的那一截看着像一层雾，雾里的内容反而比下面清楚。
 * - 只模糊这一条：内容录进一层，带子下面照常画这一层（裁掉带子那一截），带子里再把它画进只有带子大小的一块，在它上面按位置模糊，
 *   画的时候裁回带子：模糊不溢到滚动区上面（状态栏后面始终是纯底色）。
 *   Android 13 起用 Compose 的渐进模糊（[BlurRadiusSpec]），每一行的半径连续变化；Android 12 叠几张不同半径的模糊，
 *   按位置交叉淡入淡出（[ScrollEdge.layerWeight]）。模糊效果按带子尺寸和浓度档位缓存，滚动时不新建。
 * - 不模糊时（Android 10 / 11，或者 [blur] 为 false）是原来的淡出：有顶栏时内容在顶栏下沿裁掉（顶栏后面不透出内容），
 *   在它下面 [ScrollEdge.FadeHeight]（24 dp）里盖一条底色到透明的渐变。滚动区后面都是一整块纯色（页面底色、说明卡的 inkFill），
 *   盖同色渐变和把内容按透明度淡掉算出来的像素一样，每帧只多画一个矩形。
 *   裁掉只是不画，读屏、下拉光晕不跟着裁：[ToolScaffold] 不模糊时不让顶栏浮在滚动区上面，也不传 [barPx]，滚动区照原来从顶栏下沿开始。
 *
 * SurfaceView（GL 画面）在窗口下面单独合成，画不进图层，模糊不到：滚动内容里有它时传 `blur = false`。
 * 相机预览用的 TextureView、图表都能模糊。
 *
 * 用法：放在滚动修饰符（`verticalScroll`）外面、或者 `LazyColumn` 自己的 modifier 上，并且在避让状态栏之类的内边距之后：
 * 过渡从这个修饰符的上边缘画起。[color] 必须是滚动区后面的底色，不然看得出一条色带。
 * 滚动位置和顶栏高度只在绘制阶段读：滚动时不重组，只重画这一条。
 *
 * ```
 * val scroll = rememberScrollState()
 * Column(Modifier.fillMaxSize().scrollEdgeFade(scroll, ToolboxTheme.colors.background).verticalScroll(scroll)) { … }
 * ```
 *
 * 已经用上的：[ToolScaffold]（工具页、数据源页、分类页，模糊时内容从顶栏后面滚过）、首页列表（状态栏下面那条线）、搜索页的结果列表、
 * [InfoSheet] 的内部滚动，以及频闪的确认卡、声级计的校准卡。
 *
 * @param state [ScrollState] 或 [LazyListState]；别的可滚动状态只按「是否已经往下滚过」开关，没有渐入。
 * @param barPx 浮在滚动区上沿的顶栏有多高（像素）；没有顶栏时 null。
 * @param blur 为 false 时不模糊，只淡出。
 */
fun Modifier.scrollEdgeFade(
    state: ScrollableState,
    color: Color,
    barPx: IntState? = null,
    blur: Boolean = true,
): Modifier = this then ScrollEdgeFadeElement(state, color, barPx, blur)

/**
 * 过渡带在这台设备上模糊不模糊：Android 12 起才有 RenderEffect；[requested] 为 false（滚动内容里有 SurfaceView）时也不模糊。
 * 和 [scrollEdgeFade] 的判断一致，给要按它排版（顶栏浮不浮在滚动区上面）、要知道过渡带盖住多高（[ScrollEdge.coveredPx]）的地方用。
 */
internal fun scrollEdgeBlurs(requested: Boolean): Boolean = requested && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** 过渡带的尺寸和曲线。纯函数部分有单元测试。 */
internal object ScrollEdge {
    /** 淡出带高度（不模糊时）：从滚动区上边缘（完全是底色）到内容完全不透明。没有顶栏时也是模糊带的高度。 */
    val FadeHeight = 24.dp

    /** 滚动多远以后过渡带到满浓度。 */
    val Ramp = 12.dp

    /**
     * 浮着顶栏时，模糊带比顶栏多往下伸出的高度。底色在这一截里从 [TITLE_VEIL] 淡到 0，淡出发生在标题下面，不压在标题的字上。
     * 不超过工具页内容离顶栏的距离（块间距 12 / 14）：静止时内容不在带子里。
     */
    val BarOverhang = 12.dp

    /**
     * 顶栏那一截里底色的最低不透明度。深色块滚到标题后面时，标题（ink）对「底色按这个浓度盖在 inkFill / 取景框底色上」
     * 是 4.2:1 / 3.5:1，高于大字号要求的 3:1（分别只要 0.24 / 0.34，留了余量）。
     */
    const val TITLE_VEIL = 0.4f

    /**
     * 模糊带最上沿的模糊半径占带高的比例（半径按 Compose 渐进模糊的算法，σ = 半径 / 2）。
     * 工具页的带子默认高 80 dp（68 dp 顶栏加 [BarOverhang]），最上沿约 20 dp；没有顶栏的 24 dp 带子约 6 dp，两种带子模糊变强的快慢一样。
     */
    const val EDGE_BLUR_RATIO = 0.25f

    /** 往上滚的头一段里，模糊半径跟着浓度分几档变大：每档的模糊效果只建一次。 */
    const val BLUR_LEVELS = 4

    /** Android 12 上叠几张不同半径的模糊（不算清晰的原图）。每多一张多一遍整条带子的模糊。 */
    const val BLUR_LAYERS = 2

    /** 渐变、模糊半径取几个点：每 1/8 一个，折线近似 smoothstep，肉眼看不出折角。 */
    const val STOPS = 9

    /**
     * 浮着顶栏时，底色在顶栏下面伸出的那一截里再取几个点（不算顶栏下沿那个）：12 dp 里每 1.5 dp 一个。
     * 这一截的曲线先陡后缓，点少了折线的折角看得出来（每个折角都是一条淡淡的线）。
     */
    const val OVERHANG_STOPS = 8

    /** 系统模糊把半径换成 σ 的系数（σ = 系数 × 半径 + 0.5）。 */
    private const val PLATFORM_SIGMA_SCALE = 0.57735f

    /** 过渡带的浓度：没滚动（或顶部回弹拉伸）时 0，滚过 [rampPx] 以后 1，中间按距离线性增加。 */
    fun strength(scrolledPx: Float, rampPx: Float): Float = when {
        scrolledPx <= 0f -> 0f
        rampPx <= 0f -> 1f
        else -> (scrolledPx / rampPx).coerceIn(0f, 1f)
    }

    private fun smoothstep(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** 淡出带里离上边缘 [fraction]（0–1）处底色的不透明度：上边缘 1，下边缘 0，中间 smoothstep。 */
    fun opacityAt(fraction: Float): Float = 1f - smoothstep(fraction)

    /** 淡出带的竖向渐变色标：同一个颜色，不透明度按 [opacityAt] 从 1 降到 0。 */
    fun colorStops(color: Color): Array<Pair<Float, Color>> = stops(color) { opacityAt(it) }

    /**
     * 模糊从带子下沿往上，到带高的这个比例处变满（再往上一直是最上沿的半径）。
     * 比满带子变满早：带子中间已经够模糊，不会显得比下面清楚；比一进来就陡升晚：下沿那一截是「稍稍模糊」，看不出从哪一行开始。
     */
    const val BLUR_FULL_AT = 0.8f

    /**
     * 模糊带里离上边缘 [fraction]（0–1）处的模糊半径，占最上沿半径的比例：上沿 1，下沿 0。
     * 从下沿往上按 smoothstep 变大，到 [BLUR_FULL_AT] 变满：下沿起步是平的，不清楚 → 稍稍模糊 → 模糊，中间没有折角。
     */
    fun blurAt(fraction: Float): Float = smoothstep((1f - fraction.coerceIn(0f, 1f)) / BLUR_FULL_AT)

    /**
     * 带子下沿往上这么高里，模糊图从无到有叠在清晰的原图上（[fadeInAt]）。
     * 系统和 Compose 的模糊都是半径不到 1 像素就完全不模糊、一到 1 像素就是一档看得出的模糊，在那一行留下一条线；
     * 交叉淡入把这一档摊开。这一截的半径还很小，原图和模糊图叠在一起看不出重影。
     */
    val FadeIn = 16.dp

    /** 离带子下沿 [fromBottomPx] 处模糊图占多少（0–1）：下沿 0，往上 [fadePx] 处 1，中间 smoothstep。 */
    fun fadeInAt(fromBottomPx: Float, fadePx: Float): Float = if (fadePx <= 0f) 1f else smoothstep(fromBottomPx / fadePx)

    /**
     * 没有顶栏的模糊带上面盖的底色的不透明度：上沿 1（滚动区的边看不出来），下沿 0，比淡出带（[opacityAt]）浓。
     * 带子中间约 0.75：模糊过的内容依稀可见；靠近下沿很快变淡，内容出了带子已经清楚。浮着顶栏时用 [barVeilAt]。
     */
    fun veilAt(fraction: Float): Float {
        val s = smoothstep(fraction)
        return 1f - s * s
    }

    /** 没有顶栏时模糊带上面那层底色的竖向渐变色标，不透明度按 [veilAt]。 */
    fun veilStops(color: Color): Array<Pair<Float, Color>> = stops(color) { veilAt(it) }

    /**
     * 浮着顶栏的模糊带上面盖的底色的不透明度。[fraction] 是离带子上沿的位置（0–1），[barFraction] 是顶栏下沿在带子里的位置。
     * 从带子下沿往上一路变浓、中间不停：顶栏那一截从 [TITLE_VEIL] 变浓到 1，起头快、到上沿变平（1 − (1 − s)²）；
     * 下面伸出的那一截（[BarOverhang]）从 0 平着起来，到顶栏下沿正好是 [TITLE_VEIL]，而且变浓的快慢和顶栏那一截的起头一样（三次 Hermite）。
     * 两段在顶栏下沿值和坡度都接得上：坡度一变，人眼会在那一行看到一条亮线（马赫带）。
     * 也不让两段在顶栏下沿都变平：那样有一截停在 [TITLE_VEIL]，看着像一层雾，雾里只轻轻模糊过的内容反而显得比下面清楚。
     * 标题的字总在顶栏里，大字体、两行标题时顶栏变高也一样，后面的底色不低于 [TITLE_VEIL]。
     * 默认 68 dp 的顶栏：顶栏中间约 0.85，标题中线附近约 0.75，标题字的下沿约 0.6，模糊过的内容在标题后面依稀可见。
     */
    fun barVeilAt(fraction: Float, barFraction: Float): Float = when {
        fraction < barFraction -> {
            val s = 1f - fraction / barFraction
            TITLE_VEIL + (1f - TITLE_VEIL) * (1f - (1f - s) * (1f - s))
        }
        barFraction >= 1f -> TITLE_VEIL
        else -> {
            val t = ((1f - fraction) / (1f - barFraction)).coerceIn(0f, 1f)
            // 顶栏那一截在下沿的坡度（每单位 fraction 是 2 (1 − TITLE_VEIL) / barFraction），换成这一截的 t 上的坡度
            val endSlope = 2f * (1f - TITLE_VEIL) * (1f - barFraction) / barFraction
            TITLE_VEIL * t * t * (3f - 2f * t) + endSlope * t * t * (t - 1f)
        }
    }

    /**
     * 浮着顶栏时那层底色的竖向渐变色标，不透明度按 [barVeilAt]：顶栏那一截 [STOPS] 个，最后一个正好在顶栏下沿
     * （色标之间是直线插值，这样画出来的底色在顶栏里也不低于 [TITLE_VEIL]），下面伸出的那一截再取 [OVERHANG_STOPS] 个。
     */
    fun barVeilStops(color: Color, barFraction: Float): Array<Pair<Float, Color>> {
        val split = barFraction.coerceIn(0f, 1f)
        return Array(STOPS + OVERHANG_STOPS) { i ->
            val f = if (i < STOPS) split * i / (STOPS - 1f) else split + (1f - split) * (i - STOPS + 1) / OVERHANG_STOPS
            f to color.copy(alpha = color.alpha * barVeilAt(f, split))
        }
    }

    private inline fun stops(color: Color, opacity: (Float) -> Float): Array<Pair<Float, Color>> = Array(STOPS) { i ->
        val f = i / (STOPS - 1f)
        f to color.copy(alpha = color.alpha * opacity(f))
    }

    /**
     * 模糊带的高度：上面浮着顶栏时是顶栏的高度再加 [overhangPx]（[BarOverhang]），内容从顶栏后面滚过，到标题下面才清楚；
     * 没有顶栏时是 [fadePx]。
     */
    fun blurBandPx(barPx: Float, fadePx: Float, overhangPx: Float): Float = if (barPx > 0f) barPx + overhangPx else fadePx

    /**
     * 从滚动区上边缘量起，被顶栏和过渡带盖住、看不清的高度：获得焦点的输入框之类要滚到它下面。
     * 模糊时是模糊带；淡出时是顶栏加上它下面的淡出带（[barPx] 是浮在滚动区上面的顶栏，顶栏不浮在上面时传 0）。
     */
    fun coveredPx(barPx: Float, fadePx: Float, overhangPx: Float, blur: Boolean): Float =
        if (blur) blurBandPx(barPx, fadePx, overhangPx) else barPx.coerceAtLeast(0f) + fadePx

    /** 模糊带最上沿的模糊半径。 */
    fun edgeRadiusPx(bandPx: Float): Float = bandPx.coerceAtLeast(0f) * EDGE_BLUR_RATIO

    /** 过渡浓度对应的模糊档位：没滚动时 0，有一点浓度就至少一档，满浓度是 [BLUR_LEVELS]。 */
    fun blurLevel(strength: Float): Int = ceil(strength.coerceIn(0f, 1f) * BLUR_LEVELS).toInt()

    /** 第 [level] 档时，模糊带里离上边缘 [fraction] 处的模糊半径。 */
    fun radiusAt(fraction: Float, edgeRadiusPx: Float, level: Int): Float =
        edgeRadiusPx * blurAt(fraction) * level.coerceIn(0, BLUR_LEVELS) / BLUR_LEVELS

    /**
     * Android 12 的分层模糊：第 [layer] 张（0 是清晰的原图，k 是半径为最上沿 k / [layers] 的模糊）在 [fraction] 处占多少。
     * 这里要的半径落在哪两张之间，就按离两张的远近分给它们，别的张为 0；各张加起来是 1。
     */
    fun layerWeight(layer: Int, fraction: Float, layers: Int = BLUR_LAYERS): Float {
        val wanted = blurAt(fraction) * layers
        return (1f - abs(wanted - layer)).coerceIn(0f, 1f)
    }

    /**
     * 系统模糊（`RenderEffect.createBlurEffect`）的半径参数：系统按 σ = 0.57735 × 半径 + 0.5 换算，
     * Compose 的渐进模糊是 σ = 半径 / 2。换成同样的 σ，Android 12 和 13 上同一个位置一样模糊。
     */
    fun platformRadius(radiusPx: Float): Float = ((radiusPx / 2f - 0.5f) / PLATFORM_SIGMA_SCALE).coerceAtLeast(0f)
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
    val barPx: IntState?,
    val blur: Boolean,
) : ModifierNodeElement<ScrollEdgeFadeNode>() {
    override fun create() = ScrollEdgeFadeNode(state, color, barPx, blur)

    override fun update(node: ScrollEdgeFadeNode) {
        node.state = state
        node.color = color
        node.barPx = barPx
        node.blur = blur
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "scrollEdgeFade"
        properties["state"] = state
        properties["color"] = color
        properties["barPx"] = barPx
        properties["blur"] = blur
    }
}

private class ScrollEdgeFadeNode(
    var state: ScrollableState,
    var color: Color,
    var barPx: IntState?,
    var blur: Boolean,
) : Modifier.Node(), DrawModifierNode {

    // 渐变按颜色、高度和顶栏下沿的位置缓存，滚动时不重新建
    private val fade = GradientCache { color, _ -> ScrollEdge.colorStops(color) }
    private val veil = GradientCache { color, barFraction ->
        if (barFraction > 0f) ScrollEdge.barVeilStops(color, barFraction) else ScrollEdge.veilStops(color)
    }

    // 模糊时：内容先录进一层（只是一份绘制记录，不开离屏缓冲），带子下面、带子里各画一次这一层，不调两遍 drawContent；
    // 带子那一块只有带子大小，模糊效果按浓度档位缓存（带子尺寸、密度变了才重建）
    private var contentLayer: GraphicsLayer? = null
    private var bandNode: RenderNode? = null
    private val bandCanvas = CanvasHolder()
    private val bandScope = CanvasDrawScope()
    private val effects = arrayOfNulls<RenderEffect>(ScrollEdge.BLUR_LEVELS)
    private var effectsSize = IntSize.Zero
    private var effectsDensity = 0f

    // 正在画的这一次：录内容时调它的 drawContent。录制用的 lambda 只建一次，不每帧新建
    private var drawing: ContentDrawScope? = null
    private val recordContent: DrawScope.() -> Unit = { drawing?.drawContent() }
    private val recordBand: DrawScope.() -> Unit = { contentLayer?.let { drawLayer(it) } }

    override fun onDetach() {
        contentLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        contentLayer = null
        bandNode?.discardDisplayList()
        bandNode = null
        effects.fill(null)
        effectsSize = IntSize.Zero
    }

    override fun ContentDrawScope.draw() {
        // 在这里读滚动位置和顶栏高度：滚动只让这一层重画，不重组
        val strength = ScrollEdge.strength(state.scrolledPx(), ScrollEdge.Ramp.toPx())
        val bar = (barPx?.intValue ?: 0).toFloat().coerceIn(0f, size.height)
        val fadePx = ScrollEdge.FadeHeight.toPx()
        if (blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            drawBlurred(strength, bar, ScrollEdge.blurBandPx(bar, fadePx, ScrollEdge.BarOverhang.toPx()))
        } else {
            drawFaded(strength, bar, fadePx)
        }
    }

    /** 原来的淡出：顶栏后面不放内容，顶栏下面 [ScrollEdge.FadeHeight] 里盖一条同色渐变。 */
    private fun ContentDrawScope.drawFaded(strength: Float, bar: Float, fadePx: Float) {
        if (bar > 0f) clipRect(top = bar) { this@drawFaded.drawContent() } else drawContent()
        if (strength <= 0f) return
        val height = fadePx.coerceAtMost(size.height - bar)
        if (height <= 0f) return
        translate(top = bar) {
            drawRect(fade.brush(color, height), size = Size(size.width, height), alpha = strength)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun ContentDrawScope.drawBlurred(strength: Float, bar: Float, bandPx: Float) {
        val level = ScrollEdge.blurLevel(strength)
        val band = ceil(bandPx.coerceAtMost(size.height)).toInt()
        val width = ceil(size.width).toInt()
        if (level == 0 || band <= 0 || width <= 0) {
            drawContent()
            return
        }
        val graphics = requireGraphicsContext()
        val content = contentLayer ?: graphics.createGraphicsLayer().also { contentLayer = it }
        drawing = this
        content.record(block = recordContent)
        drawing = null
        // 带子下面：清晰的内容
        clipRect(top = band.toFloat()) { drawLayer(content) }
        // 带子里：同一份内容画进只有带子大小的一块，在它上面按位置模糊；带子下沿半径是 0，和下面的内容接得上。
        // 模糊的输出会比这一块大出一圈（上沿半径最大，约 20 dp），不裁的话会溢到滚动区上面的状态栏里，
        // 底色只盖带子这一截，盖不住溢出去的部分：画的时候裁回带子
        clipRect(bottom = band.toFloat()) { drawBand(IntSize(width, band), level) }
        // 再盖一层底色：越往上越浓，最上沿完全是底色；有顶栏时顶栏那一截不低于 TITLE_VEIL，标题看得清
        val height = band.toFloat()
        val barFraction = if (bar > 0f) (bar / height).coerceAtMost(1f) else 0f
        drawRect(veil.brush(color, height, barFraction), size = Size(size.width, height), alpha = strength)
    }

    /**
     * 模糊的那一块。用系统的 [RenderNode]，不用 [GraphicsLayer]：它裁在自己的边上（默认就裁），系统算脏区时也认。
     * 同一份内容画了两遍，里面有一块在动（实时曲线、读数），系统弄不清第二遍里动的是哪一块，会把第二遍所在的整个范围都算成要重画；
     * 裁住以后最多是这条带子，不裁就是整个窗口，页面滚下去一点以后每一帧都要全部重画。
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun DrawScope.drawBand(bandSize: IntSize, level: Int) {
        val canvas = drawContext.canvas.nativeCanvas
        if (!canvas.isHardwareAccelerated) {
            // 软件画布（截图）没有模糊，照原样画
            recordBand()
            return
        }
        val node = bandNode ?: RenderNode("scroll-edge").also { bandNode = it }
        node.setPosition(0, 0, bandSize.width, bandSize.height)
        node.setRenderEffect(effect(bandSize, level).asAndroidRenderEffect())
        val recording = node.beginRecording()
        try {
            bandCanvas.drawInto(recording) { bandScope.draw(this@drawBand, layoutDirection, this, bandSize.toSize(), recordBand) }
        } finally {
            node.endRecording()
        }
        canvas.drawRenderNode(node)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun DrawScope.effect(bandSize: IntSize, level: Int): RenderEffect {
        if (bandSize != effectsSize || density != effectsDensity) {
            effects.fill(null)
            effectsSize = bandSize
            effectsDensity = density
        }
        val index = level - 1
        return effects[index] ?: buildEffect(bandSize, level).also { effects[index] = it }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun buildEffect(bandSize: IntSize, level: Int): RenderEffect {
        val edge = ScrollEdge.edgeRadiusPx(bandSize.height.toFloat())
        val density = requireDensity()
        val blurred = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            progressiveBlur(bandSize, edge, level, density).asAndroidRenderEffect()
        } else {
            layeredBlur(bandSize, edge, level)
        }
        return fadeIn(blurred, bandSize, with(density) { ScrollEdge.FadeIn.toPx() }).asComposeRenderEffect()
    }
}

/** 一条竖向渐变，按颜色、高度和顶栏下沿在带子里的位置（没有顶栏时 0）缓存：滚动时不重新建。 */
private class GradientCache(private val stops: (color: Color, barFraction: Float) -> Array<Pair<Float, Color>>) {
    private var brush: Brush? = null
    private var color = Color.Unspecified
    private var height = 0f
    private var barFraction = 0f

    fun brush(color: Color, height: Float, barFraction: Float = 0f): Brush {
        val cached = brush
        if (cached != null && this.color == color && this.height == height && this.barFraction == barFraction) return cached
        return Brush.verticalGradient(*stops(color, barFraction), startY = 0f, endY = height).also {
            brush = it
            this.color = color
            this.height = height
            this.barFraction = barFraction
        }
    }
}

/**
 * Android 13 起：Compose 的渐进模糊，每一行的半径按 [ScrollEdge.radiusAt] 连续变化（[ScrollEdge.STOPS] 个点之间线性插值）。
 * 边缘按 Clamp 处理：贴着屏幕左右边的内容在边上不会变透明。
 */
private fun progressiveBlur(bandSize: IntSize, edgeRadiusPx: Float, level: Int, density: Density): RenderEffect {
    val stops = List(ScrollEdge.STOPS) { i ->
        val f = i / (ScrollEdge.STOPS - 1f)
        BlurStop(f, with(density) { ScrollEdge.radiusAt(f, edgeRadiusPx, level).toDp() })
    }
    return BlurRadiusSpec.verticalGradient(stops).createRenderEffect(bandSize.toSize(), density, TileMode.Clamp)
}

/**
 * Android 12：系统模糊没有逐行变的半径。叠 [ScrollEdge.BLUR_LAYERS] 张不同半径的模糊和清晰的原图，
 * 每张乘一条竖向渐变遮罩（[ScrollEdge.layerWeight]）再加起来：相邻两张之间交叉淡入淡出，比只叠一张模糊更接近逐行变化。
 */
@RequiresApi(Build.VERSION_CODES.S)
private fun layeredBlur(bandSize: IntSize, edgeRadiusPx: Float, level: Int): android.graphics.RenderEffect {
    val layers = ScrollEdge.BLUR_LAYERS
    val positions = FloatArray(ScrollEdge.STOPS) { it / (ScrollEdge.STOPS - 1f) }
    var sum = maskedLayer(android.graphics.RenderEffect.createOffsetEffect(0f, 0f), 0, layers, positions, bandSize)
    for (layer in 1..layers) {
        val radius = ScrollEdge.platformRadius(edgeRadiusPx * layer / layers * level / ScrollEdge.BLUR_LEVELS)
        val source = if (radius > 0f) {
            android.graphics.RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
        } else {
            android.graphics.RenderEffect.createOffsetEffect(0f, 0f)
        }
        sum = android.graphics.RenderEffect.createBlendModeEffect(
            sum,
            maskedLayer(source, layer, layers, positions, bandSize),
            BlendMode.PLUS,
        )
    }
    return sum
}

/** 一张（原图或某个半径的模糊）乘上它的竖向遮罩：遮罩的不透明度就是这张在那一行的权重。 */
@RequiresApi(Build.VERSION_CODES.S)
private fun maskedLayer(
    source: android.graphics.RenderEffect,
    layer: Int,
    layers: Int,
    positions: FloatArray,
    bandSize: IntSize,
): android.graphics.RenderEffect {
    val colors = IntArray(positions.size) { i -> maskColor(alpha8(ScrollEdge.layerWeight(layer, positions[i], layers))) }
    return masked(source, LinearGradient(0f, 0f, 0f, bandSize.height.toFloat(), colors, positions, Shader.TileMode.CLAMP))
}

/**
 * 带子下沿 [fadePx] 里，模糊图按 [ScrollEdge.fadeInAt] 从无到有叠在清晰的原图上（两张的权重加起来是 1），再往上只有模糊图。
 * 遮住的是模糊刚开始的那几行：半径不到 1 像素时完全不模糊、一到 1 像素就是一档看得出的模糊，不摊开会留下一条线。
 */
@RequiresApi(Build.VERSION_CODES.S)
private fun fadeIn(blurred: android.graphics.RenderEffect, bandSize: IntSize, fadePx: Float): android.graphics.RenderEffect {
    val height = bandSize.height.toFloat()
    val fade = fadePx.coerceAtMost(height)
    if (fade <= 0f) return blurred
    // 渐变从下沿（模糊图 0）画到下沿往上 fade 处（1），再往上按 Clamp 一直是 1
    val positions = FloatArray(ScrollEdge.STOPS) { it / (ScrollEdge.STOPS - 1f) }
    val blurAlpha = IntArray(positions.size) { i -> alpha8(ScrollEdge.fadeInAt(positions[i] * fade, fade)) }
    fun ramp(alphas: IntArray) =
        LinearGradient(0f, height, 0f, height - fade, IntArray(alphas.size) { maskColor(alphas[it]) }, positions, Shader.TileMode.CLAMP)
    return android.graphics.RenderEffect.createBlendModeEffect(
        masked(android.graphics.RenderEffect.createOffsetEffect(0f, 0f), ramp(IntArray(blurAlpha.size) { 255 - blurAlpha[it] })),
        masked(blurred, ramp(blurAlpha)),
        BlendMode.PLUS,
    )
}

/** 一张图乘上遮罩的不透明度（预乘颜色整个按它缩放）：几张按权重相加用。 */
@RequiresApi(Build.VERSION_CODES.S)
private fun masked(source: android.graphics.RenderEffect, mask: Shader): android.graphics.RenderEffect =
    android.graphics.RenderEffect.createBlendModeEffect(source, android.graphics.RenderEffect.createShaderEffect(mask), BlendMode.DST_IN)

private fun alpha8(weight: Float): Int = (weight.coerceIn(0f, 1f) * 255f).roundToInt()

private fun maskColor(alpha: Int): Int = android.graphics.Color.argb(alpha, 0, 0, 0)
