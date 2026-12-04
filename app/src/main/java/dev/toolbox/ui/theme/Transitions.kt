package dev.toolbox.ui.theme

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/*
 * 页面转场（打开、关闭工具和页面）。
 *
 * - 从卡片打开：页面从那张卡片的位置和大小展开到整屏（容器变换）。圆角从卡片的圆角变成直角，卡片的颜色被页面盖住，
 *   页面内容按卡片宽度缩小后淡入。关闭时反过来，页面收回卡片里。返回手势拖动时页面跟着手指往卡片缩，松手飞回卡片，
 *   取消就弹回整屏。
 * - 找不到卡片（应用刚启动的第一页、配置变化后重建、卡片已经滚出屏幕）：整屏横向滑动，下面那页错开四分之一并稍微压暗。
 * - 「减少动态效果」打开时没有转场。
 *
 * 用法：卡片上加 [sharedCard]（键用路由，例如 `Modifier.sharedCard(Routes.tool(id), shapes.card)`），页面这边由导航图统一处理，
 * 各页面不用管。导航图在 [dev.toolbox.core.nav.ToolboxNavHost]。
 */

/** 页面转场用的弹簧和时长。 */
object PageMotion {
    /** 整屏横向滑动：临界阻尼、不回弹。约 170 ms 走完九成，300 ms 走完 99%；被打断时带着速度接着走。 */
    val SlideStiffness = 450f

    /** 卡片 ↔ 页面的容器变换：轻微欠阻尼（约 1% 的回弹，看不出来，但落位更利落）。 */
    val ContainerStiffness = 380f
    const val ContainerDamping = 0.9f

    /** 滑动时下面那页错开的比例。 */
    const val Parallax = 0.25f

    /** 滑动时压在下面那页上的颜色。 */
    val Veil = Color(0x14000000)

    /**
     * 返回手势拖动期间的时间轴长度。拖动进度线性映射到这段时间上，松手后剩下的部分按时间线性走完，
     * 所以这也是「拖了一点就松手」时收尾动画的最长时长。
     */
    const val PredictiveMillis = 400

    /** 返回手势拖动时整屏滑动的曲线：线性，页面和手指同步。 */
    val PredictiveSlideEasing = LinearEasing

    /**
     * 返回手势拖动时容器变换的曲线：开头慢，后段加速飞向卡片，落位时减速。
     * 拖过屏宽三分之一左右页面约缩到九成，拖过一半约八成半；松手后沿同一条曲线走完剩下的部分，所以松手越早、飞得越远。
     */
    val PredictiveContainerEasing = CubicBezierEasing(0.65f, 0f, 0.3f, 1f)

    fun <T> slide(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(Spring.DampingRatioNoBouncy, SlideStiffness, visibilityThreshold)

    fun <T> container(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(ContainerDamping, ContainerStiffness, visibilityThreshold)

    fun <T> predictive(easing: androidx.compose.animation.core.Easing = PredictiveSlideEasing): FiniteAnimationSpec<T> =
        tween(PredictiveMillis, easing = easing)

    internal val SlideOffset: FiniteAnimationSpec<IntOffset> = slide(IntOffset.VisibilityThreshold)
}

/**
 * 转场的公共状态：[SharedTransitionScope]（包住导航图的 SharedTransitionLayout）和当前组合里登记过的卡片。
 * 由导航图创建，通过 [LocalPageTransitions] 提供。
 */
@Stable
class PageTransitions(internal val scope: SharedTransitionScope) {

    /** 当前组合里带 [sharedCard] 的卡片：键 → 个数、圆角（px）。只在主线程读写。 */
    private val cardCounts = HashMap<String, Int>()
    private val cardRadii = HashMap<String, Float>()

    /** SharedTransitionLayout 的宽度（px），用来按页面缩小的程度算圆角。 */
    internal var rootWidth: Float = 0f

    /**
     * 本次转场是不是返回手势拖动（预测性返回）。导航图在选转场时设置；容器变换的弹簧据此换成可拖动的线性时间轴。
     * 只在转场开始时读一次（共享元素的 [BoundsTransform] 只在动画初始化时调用）。
     */
    var predictiveBack: Boolean = false

    /**
     * 本次转场里展开或收起的那一页（上面那页）的键；不走容器变换时为 null。导航图在选转场时设置。
     *
     * 只有这个键的卡片和页面参与配对。否则两页上同键的卡片会互相配对：例如打开「光与色」时，
     * 首页的测光表实时卡片和分类页里的测光表磁贴都是 `tool/light_meter`，前者会变形成后者。
     * 共享元素读这个值时会被观察，改了会重新配对。
     */
    internal var activeKey: String? by mutableStateOf(null)

    /** 给 [sharedCard] 和 [sharedPage] 用的配对开关：键等于 [activeKey] 才参与。 */
    internal val contentConfig = object : SharedTransitionScope.SharedContentConfig {
        override val SharedTransitionScope.SharedContentState.isEnabled: Boolean
            get() = key == activeKey
    }

    /** 现在有没有这个键的卡片（打开页面时据此决定用容器变换还是横向滑动）。 */
    fun hasCard(key: String): Boolean = (cardCounts[key] ?: 0) > 0

    internal fun addCard(key: String, radiusPx: Float) {
        cardCounts[key] = (cardCounts[key] ?: 0) + 1
        cardRadii[key] = radiusPx
    }

    internal fun removeCard(key: String) {
        val left = (cardCounts[key] ?: 0) - 1
        if (left > 0) cardCounts[key] = left else cardCounts.remove(key)
    }

    internal fun cardRadius(key: String): Float = cardRadii[key] ?: 0f

    internal val boundsTransform = BoundsTransform { _, _ ->
        if (predictiveBack) PageMotion.predictive(PageMotion.PredictiveContainerEasing)
        else PageMotion.container(Rect.VisibilityThreshold)
    }

    internal fun clipFor(key: String, rampPx: Float): SharedTransitionScope.OverlayClip = MorphClip(key, rampPx)

    /**
     * 容器的圆角：按当前边界比整屏窄了多少插值，整屏时为 0（直角），窄了 [rampPx] 以上就是卡片的圆角。
     * 卡片和页面两边用同一个公式，所以在同一个边界上圆角一致；读的是每帧的边界，不触发重组。
     */
    private inner class MorphClip(private val key: String, private val rampPx: Float) : SharedTransitionScope.OverlayClip {
        private val path = Path()

        override fun getClipPath(
            sharedContentState: SharedTransitionScope.SharedContentState,
            bounds: Rect,
            layoutDirection: LayoutDirection,
            density: Density,
        ): Path {
            val shrink = (rootWidth - bounds.width).coerceAtLeast(0f)
            val t = if (rampPx > 0f) (shrink / rampPx).coerceIn(0f, 1f) else 1f
            val radius = cardRadius(key) * t
            path.rewind()
            path.addRoundRect(RoundRect(bounds, CornerRadius(radius)))
            return path
        }
    }
}

/** 包住导航图的转场状态；导航图外面（组件展示页、预览）为 null，这时 [sharedCard] 什么也不做。 */
val LocalPageTransitions = staticCompositionLocalOf<PageTransitions?> { null }

/** 当前页面（导航目的地）的进出场作用域，由导航图给每个页面提供。 */
val LocalPageVisibilityScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

/** 圆角从 0 长到卡片圆角所需的「比整屏窄多少」。 */
private val CornerRamp = 64.dp

/** 读圆角大小时假设的卡片尺寸（px），只对百分比圆角有影响。 */
private val CornerProbeSize = Size(400f, 400f)

/**
 * 打开页面的卡片：点它打开的页面从这张卡片展开，关闭时收回这里。
 *
 * - [key] 用目标页面的路由（`Routes.tool(id)`、`Routes.category(c)`、`Routes.dataSource(key)`），为 null 时什么也不做
 *   （例如还没实现的工具）。同一屏上不要有两张同键的卡片。
 * - [shape] 是卡片的形状（`ToolboxTheme.shapes.card` 这类圆角矩形），转场时页面的圆角从它的圆角开始变。
 * - 放在卡片修饰符链的最前面（在 clip、background、点击之前），这样整张卡片（连底色和形状）都参与变换。
 *   外边距（列表行之间的 padding）放在它前面，不算进卡片。
 */
fun Modifier.sharedCard(key: String?, shape: Shape): Modifier =
    if (key == null) this else this then Modifier.composed {
        val transitions = LocalPageTransitions.current
        val page = LocalPageVisibilityScope.current
        if (transitions == null || page == null || ToolboxTheme.motion.reduced) return@composed Modifier
        val density = LocalDensity.current
        // 圆角按 dp 定义，和卡片大小无关；百分比圆角（胶囊）这里拿到的值不准，卡片不用那种形状
        val radiusPx = (shape as? CornerBasedShape)?.topStart?.toPx(CornerProbeSize, density) ?: 0f
        DisposableEffect(transitions, key, radiusPx) {
            transitions.addCard(key, radiusPx)
            onDispose { transitions.removeCard(key) }
        }
        val clip = remember(transitions, key, density) { transitions.clipFor(key, with(density) { CornerRamp.toPx() }) }
        with(transitions.scope) {
            Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key, transitions.contentConfig),
                animatedVisibilityScope = page,
                // 卡片一直不透明，由盖在上面的页面淡入淡出，中途不会透出后面的列表
                enter = EnterTransition.None,
                exit = ExitTransition.None,
                boundsTransform = transitions.boundsTransform,
                // 卡片按变换中的大小重新排版：底色和圆角始终铺满容器（卡片内容少，重排很便宜）
                resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                clipInOverlayDuringTransition = clip,
            )
        }
    }

/**
 * 页面这一边：整页按卡片宽度缩放（不重排，页面再重也只是缩放绘制），打开时淡入、关闭时最后才淡出，盖在卡片上面。
 * 由导航图给每个目的地加上；没有同键卡片时什么也不做。
 */
fun Modifier.sharedPage(key: String?): Modifier =
    if (key == null) this else this then Modifier.composed {
        val transitions = LocalPageTransitions.current
        val page = LocalPageVisibilityScope.current
        if (transitions == null || page == null || ToolboxTheme.motion.reduced) return@composed Modifier
        val density = LocalDensity.current
        val clip = remember(transitions, key, density) { transitions.clipFor(key, with(density) { CornerRamp.toPx() }) }
        with(transitions.scope) {
            Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key, transitions.contentConfig),
                animatedVisibilityScope = page,
                enter = fadeIn(tween(PageFadeInMillis)),
                // 关闭时先让页面缩回去，快到卡片时再淡出露出卡片
                exit = fadeOut(tween(PageFadeOutMillis, delayMillis = PageFadeOutDelayMillis)),
                boundsTransform = transitions.boundsTransform,
                resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.FillWidth, Alignment.TopCenter),
                zIndexInOverlay = 1f,
                clipInOverlayDuringTransition = clip,
            )
        }
    }

private const val PageFadeInMillis = 150
private const val PageFadeOutMillis = 120
private const val PageFadeOutDelayMillis = 200
