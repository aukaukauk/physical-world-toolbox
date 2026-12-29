package dev.toolbox.ui.theme

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/*
 * 页面转场（打开、关闭工具和页面）。
 *
 * 只有两种，看点的是什么：
 * - 成格的卡片（首页的读数和分类色块、分类页的工具卡、数据源格子）：页面从那张卡片展开到整屏，关闭时收回卡片（容器变换）。
 *   卡片的底色先铺满容器、盖掉卡片上的字，再退掉露出页面，两边的字不重叠；圆角从卡片的圆角变成直角。
 *   下面那页原地不动、稍微压暗，展开的这一块才看得出边。
 * - 其余（通栏的列表行、设置项、按钮和图标，以及找不到卡片时：配置变化后重建、卡片已经滚出屏幕）：
 *   整屏从右侧滑入，下面那页错开四分之一，压暗的程度和上面一样。
 * - 转场里每帧只改图层的位置、缩放、透明度和裁剪，不重新排版，不用模糊和阴影；停下以后没有任何开销。
 *   整页先画成一张图再缩放，圆角只在上下两条窄带里裁（`PageLayer.kt`），被页面挡住的卡片不画（[PageTransitions.hidesCard]）。
 * - 返回只走系统的返回手势（和返回键）：系统显示它自己的返回提示，松手后才返回，页面照常收回卡片或横滑出去。
 *   不做「页面跟着手指缩」的预测性返回（清单里关掉了 enableOnBackInvokedCallback），免得和系统手势打架。
 * - 「减少动态效果」打开时没有转场。
 * - 页面展开完之前不做重活（[rememberPageSettled]）：相机、麦克风、实时读数、曲线都等转场结束再开始，
 *   转场期间页面显示和完成后同样大小的占位，收起时也不在转场中间释放相机。相机的解绑还要再往后放：
 *   等所有页面的转场都走完（[PageTransitionCount]）、主线程空闲时再一步一步做（`core/camera` 的 CameraReleaseQueue）。
 *
 * 用法：卡片上加 [sharedCard]（键用路由，例如 `Modifier.sharedCard(Routes.tool(id), shapes.card)`），页面这边由导航图统一处理，
 * 各页面不用管。导航图在 [dev.toolbox.core.nav.ToolboxNavHost]。
 */

/** 页面转场用的弹簧和时长。 */
object PageMotion {
    /** 整屏横向滑动：临界阻尼、不回弹。约 170 ms 走完九成，300 ms 走完 99%；被打断时带着速度接着走。 */
    val SlideStiffness = 450f

    /**
     * 卡片展开成页面：左右和上下各走一根弹簧，宽先到、高跟上，像把卡片拉开；不回弹（到屏幕边就停）。
     */
    const val ContainerFastStiffness = 600f
    const val ContainerSlowStiffness = 450f
    const val ContainerOpenDamping = 1f

    /**
     * 收回卡片：四条边同一根弹簧，看着是朝卡片那一点缩过去。从静止起步、不回弹，约 0.2 秒缩掉九成，0.35 秒看着已经停住。
     *
     * 必须是自带的弹簧（[SpringSpec]）。展开到一半就返回时（见 `PageHost`），只有它才带着当时的速度掉头；
     * 换成别的曲线，转场会把它改成一根很硬的默认弹簧，一下就缩没了。
     */
    const val ContainerCloseStiffness = 324f

    /** 滑动时下面那页错开的比例。 */
    const val Parallax = 0.25f

    /** 压在下面那页上的颜色，两种转场一样。 */
    val Veil = Color(0x1F000000)

    /** 转场结束后才出现的内容（相机画面）淡入、离开时盖回占位的时长。 */
    const val ContentFadeMillis = 150

    fun <T> slide(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(Spring.DampingRatioNoBouncy, SlideStiffness, visibilityThreshold)

    internal val ContainerOpen = SidesSpring(
        horizontal = FloatSpringSpec(ContainerOpenDamping, ContainerFastStiffness, BoundsThreshold),
        vertical = FloatSpringSpec(ContainerOpenDamping, ContainerSlowStiffness, BoundsThreshold),
    )
    internal val ContainerClose: SpringSpec<Rect> =
        spring(Spring.DampingRatioNoBouncy, ContainerCloseStiffness, Rect(CloseThreshold, CloseThreshold, CloseThreshold, CloseThreshold))

    /** 收回时下面那页跟着框一起变亮。 */
    internal val Unveil: FiniteAnimationSpec<Color> = spring(Spring.DampingRatioNoBouncy, ContainerCloseStiffness)

    /** 相机画面这类晚到的内容的淡入淡出；「减少动态效果」时直接切换。 */
    fun <T> contentFade(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(ContentFadeMillis, easing = LinearEasing)

    internal val SlideOffset: FiniteAnimationSpec<IntOffset> = slide(IntOffset.VisibilityThreshold)
}

/** 容器边界差到多少像素以内算到位。 */
private const val BoundsThreshold = 0.5f

/** 收回的最后两个像素看不出来；早点算到位，下面那页早点能点。 */
private const val CloseThreshold = 2f

/**
 * 矩形的弹簧：左右两边用 [horizontal]，上下两边用 [vertical]。
 * 自带的 `spring<Rect>` 四条边只能同快同慢；中途被打断时和它一样带着速度接着走。
 */
internal class SidesSpring(
    private val horizontal: FloatSpringSpec,
    private val vertical: FloatSpringSpec,
) : FiniteAnimationSpec<Rect> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<Rect, V>): VectorizedFiniteAnimationSpec<V> {
        @Suppress("UNCHECKED_CAST") // Rect 的向量就是（左、上、右、下）四维
        return Vectorized(horizontal, vertical) as VectorizedFiniteAnimationSpec<V>
    }

    private class Vectorized(
        private val x: FloatSpringSpec,
        private val y: FloatSpringSpec,
    ) : VectorizedFiniteAnimationSpec<AnimationVector4D> {

        override fun getValueFromNanos(
            playTimeNanos: Long,
            initialValue: AnimationVector4D,
            targetValue: AnimationVector4D,
            initialVelocity: AnimationVector4D,
        ) = AnimationVector4D(
            x.getValueFromNanos(playTimeNanos, initialValue.v1, targetValue.v1, initialVelocity.v1),
            y.getValueFromNanos(playTimeNanos, initialValue.v2, targetValue.v2, initialVelocity.v2),
            x.getValueFromNanos(playTimeNanos, initialValue.v3, targetValue.v3, initialVelocity.v3),
            y.getValueFromNanos(playTimeNanos, initialValue.v4, targetValue.v4, initialVelocity.v4),
        )

        override fun getVelocityFromNanos(
            playTimeNanos: Long,
            initialValue: AnimationVector4D,
            targetValue: AnimationVector4D,
            initialVelocity: AnimationVector4D,
        ) = AnimationVector4D(
            x.getVelocityFromNanos(playTimeNanos, initialValue.v1, targetValue.v1, initialVelocity.v1),
            y.getVelocityFromNanos(playTimeNanos, initialValue.v2, targetValue.v2, initialVelocity.v2),
            x.getVelocityFromNanos(playTimeNanos, initialValue.v3, targetValue.v3, initialVelocity.v3),
            y.getVelocityFromNanos(playTimeNanos, initialValue.v4, targetValue.v4, initialVelocity.v4),
        )

        override fun getDurationNanos(
            initialValue: AnimationVector4D,
            targetValue: AnimationVector4D,
            initialVelocity: AnimationVector4D,
        ): Long = maxOf(
            maxOf(
                x.getDurationNanos(initialValue.v1, targetValue.v1, initialVelocity.v1),
                x.getDurationNanos(initialValue.v3, targetValue.v3, initialVelocity.v3),
            ),
            maxOf(
                y.getDurationNanos(initialValue.v2, targetValue.v2, initialVelocity.v2),
                y.getDurationNanos(initialValue.v4, targetValue.v4, initialVelocity.v4),
            ),
        )
    }
}

/**
 * 转场的公共状态：[SharedTransitionScope]（包住导航图的 SharedTransitionLayout）和当前组合里登记过的卡片。
 * 由导航图创建，通过 [LocalPageTransitions] 提供。
 */
@Stable
class PageTransitions(internal val scope: SharedTransitionScope) {

    /** 当前组合里带 [sharedCard] 的卡片：键 → 个数、圆角（px）、圆角的平滑度、底色。只在主线程读写。 */
    private val cardCounts = HashMap<String, Int>()
    private val cardRadii = HashMap<String, Float>()
    private val cardSmoothings = HashMap<String, Float>()
    private val cardColors = HashMap<String, Color>()
    private val cardHeights = HashMap<String, Float>()

    /** SharedTransitionLayout 的大小（px），用来按页面缩小的程度算圆角。 */
    internal var rootSize: Size = Size.Zero

    /**
     * 本次转场里展开或收起的那一页（上面那页）的键；不走容器变换时为 null。导航图在选转场时设置。
     *
     * 只有这个键的卡片和页面参与配对。否则两页上同键的卡片会互相配对：例如打开「光学」时，
     * 首页的照度计实时卡片和分类页里的照度计磁贴都是 `tool/light_meter`，前者会变形成后者。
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

    internal fun addCard(key: String, radiusPx: Float, smoothing: Float, color: Color) {
        cardCounts[key] = (cardCounts[key] ?: 0) + 1
        cardRadii[key] = radiusPx
        cardSmoothings[key] = smoothing
        cardColors[key] = color
    }

    internal fun removeCard(key: String) {
        val left = (cardCounts[key] ?: 0) - 1
        if (left > 0) cardCounts[key] = left else cardCounts.remove(key)
    }

    internal fun cardRadius(key: String): Float = cardRadii[key] ?: 0f

    internal fun cardSmoothing(key: String): Float = cardSmoothings[key] ?: 0f

    /** 卡片自己的高度（px），转场里也不变。 */
    internal fun cardResized(key: String, height: Float) {
        cardHeights[key] = height
    }

    /** 页面收到 [height] 这么高时，从整屏到卡片走完了几成。 */
    internal fun closeDone(key: String, height: Float): Float =
        closeDone(rootSize.height, cardHeights[key] ?: 0f, height)

    internal fun cardColor(key: String): Color = cardColors[key] ?: Color.Transparent

    /** 变大是展开，变小是收回。 */
    internal val boundsTransform = BoundsTransform { from, to ->
        if (to.height >= from.height) PageMotion.ContainerOpen else PageMotion.ContainerClose
    }

    /**
     * 正在展开或收起的那一页上，卡片底色盖住它的程度（1 全盖住，0 完全露出页面）；没有这样的页面时为 null。
     * 由 [sharedPage] 登记，给下面的卡片判断自己还看不看得见。
     */
    internal var activeCover: State<Float>? by mutableStateOf(null)

    /**
     * 键是 [key] 的卡片现在是不是被上面的页面完全挡住：底色开始退掉时页面早已淡入完，收起时底色盖满以后页面才开始淡出，
     * 所以只要底色不是全盖着，页面就是不透明的，下面和它一样大的卡片不用画。
     */
    internal fun hidesCard(key: String): Boolean = key == activeKey && (activeCover?.value ?: 1f) < 1f

    internal fun clipFor(key: String, rampPx: Float): SharedTransitionScope.OverlayClip = MorphClip(key, rampPx)

    /**
     * 容器的圆角：按当前边界比整屏小了多少插值（宽和高里差得多的那个，通栏的卡片一开始就和屏幕差不多宽），
     * 整屏时为 0（直角），小了 [rampPx] 以上就是卡片的圆角。
     * 卡片和页面两边用同一个公式，所以在同一个边界上圆角一致；读的是每帧的边界，不触发重组。
     */
    internal fun morphRadius(key: String, width: Float, height: Float, rampPx: Float): Float {
        val shrink = maxOf(rootSize.width - width, rootSize.height - height, 0f)
        val t = if (rampPx > 0f) (shrink / rampPx).coerceIn(0f, 1f) else 1f
        return cardRadius(key) * t
    }

    /**
     * 卡片在转场里的裁切。圆角和卡片的形状一样是平滑圆角（平滑度取卡片形状的），收回卡片的最后一帧和卡片自己的轮廓完全重合，
     * 不会跳一下。页面那边按同样的圆角自己裁（[pageFrame]）。
     */
    private inner class MorphClip(private val key: String, private val rampPx: Float) : SharedTransitionScope.OverlayClip {
        private val path = SmoothRoundRectPath()

        override fun getClipPath(
            sharedContentState: SharedTransitionScope.SharedContentState,
            bounds: Rect,
            layoutDirection: LayoutDirection,
            density: Density,
        ): Path {
            val radius = morphRadius(key, bounds.width, bounds.height, rampPx)
            return path.update(bounds.left, bounds.top, bounds.right, bounds.bottom, radius, cardSmoothing(key))
        }
    }
}

/** 共享边界外面不另裁：页面自己裁好了。 */
private object NoClip : SharedTransitionScope.OverlayClip {
    override fun getClipPath(
        sharedContentState: SharedTransitionScope.SharedContentState,
        bounds: Rect,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Path? = null
}

/** 包住导航图的转场状态；导航图外面（组件展示页、预览）为 null，这时 [sharedCard] 什么也不做。 */
val LocalPageTransitions = staticCompositionLocalOf<PageTransitions?> { null }

/** 当前页面（导航目的地）的进出场作用域，由导航图给每个页面提供。 */
val LocalPageVisibilityScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

// ── 页面展开完了没有 ──

/**
 * 一个页面在转场里走到了哪一步，由导航图给每个页面提供（[LocalPageStage]）。页面里用 [rememberPageSettled]、
 * [rememberPageLeaving]、[collectAsStateWhenSettled] 读，一般不直接用这个类。
 *
 * - [settled]：打开的转场已经走完（容器变换落位、横滑停稳）。变成 true 以后一直是 true，直到页面离开组合。
 *   没有转场时一开始就是 true：应用冷启动的第一页、「减少动态效果」、进程被回收后恢复、配置变化后重建。
 *   转场卡住、被打断时最多等 [PageStageRules.SETTLE_TIMEOUT_MILLIS]，不会一直是 false。
 * - [leaving]：页面正在离开（返回时收回卡片、被新页面盖住时滑走）。离开被打断、又回到这一页时变回 false。
 */
@Stable
class PageStage internal constructor(settled: Boolean) {
    internal val settledState = mutableStateOf(settled)
    internal val leavingState = mutableStateOf(false)

    val settled: Boolean get() = settledState.value
    val leaving: Boolean get() = leavingState.value
}

/** 当前页面的转场阶段；导航图外面（组件展示页、预览）为 null，这时算作一直展开完、从不离开。 */
val LocalPageStage = staticCompositionLocalOf<PageStage?> { null }

/**
 * 整个导航图里现在有几页在转场中（打开、收起、横滑还没走完）。每页的 [rememberPageStage] 维护：
 * 自己的转场开始时加一，走完或页面离开组合时减一。给「等转场都结束再做」的主线程重活用（相机的延后释放）。
 * 只在主线程读写。
 */
object PageTransitionCount {
    /** 正在转场的页面数；0 表示没有页面在动。 */
    var running: Int = 0
        private set

    internal fun begin() {
        running++
    }

    internal fun end() {
        if (running > 0) running--
    }
}

/**
 * [PageStage] 的判定（纯函数，有单元测试）。[EnterExitState] 是页面自己的进出场状态（`AnimatedVisibilityScope.transition`）：
 * 打开时 PreEnter → Visible，离开时 Visible → PostExit；没有转场的页面一开始就是 Visible → Visible。
 */
internal object PageStageRules {
    /** 打开转场最多等这么久（容器变换约 0.5 秒落位）；超过就当展开完了，页面不会一直不开始干活。 */
    const val SETTLE_TIMEOUT_MILLIS = 1_200L

    /**
     * 现在算不算展开完（调用方锁存：一旦为 true 就不再变回 false）。
     *
     * @param entryResumed 页面的生命周期到了 RESUMED：导航图在转场全部结束后才把页面推到 RESUMED。
     * @param timedOut 从页面进入组合起已经过了 [SETTLE_TIMEOUT_MILLIS]。
     */
    fun settled(
        reduced: Boolean,
        current: EnterExitState,
        target: EnterExitState,
        entryResumed: Boolean = false,
        timedOut: Boolean = false,
    ): Boolean = when {
        reduced -> true
        // 还没展开完就开始离开（打开途中按了返回）：不再开始干活，等页面离开组合
        target != EnterExitState.Visible -> false
        current == EnterExitState.Visible -> true
        else -> entryResumed || timedOut
    }

    fun leaving(target: EnterExitState): Boolean = target == EnterExitState.PostExit

    /** 一次观察后的 (settled, leaving)：settled 锁存（[wasSettled] 为 true 就一直是 true），leaving 跟着目标状态走。 */
    fun next(
        wasSettled: Boolean,
        reduced: Boolean,
        current: EnterExitState,
        target: EnterExitState,
        entryResumed: Boolean,
        timedOut: Boolean,
    ): Pair<Boolean, Boolean> =
        (wasSettled || settled(reduced, current, target, entryResumed, timedOut)) to leaving(target)
}

/**
 * 导航图给每个页面建 [PageStage]（见 `core/nav/PageTransitionSpec.kt` 的 PageContainer）。
 * [visibility] 是页面的进出场作用域，[lifecycle] 是页面（返回栈条目）的生命周期。
 *
 * 第一次组合时就判断一次，冷启动、恢复、「减少动态效果」的页面第一帧就是 settled；之后在协程里跟着转场状态更新，
 * 不让页面本身因此重组。
 */
@Composable
fun rememberPageStage(visibility: AnimatedVisibilityScope, lifecycle: Lifecycle): PageStage {
    val reduced = ToolboxTheme.motion.reduced
    val transition = visibility.transition
    val stage = remember(visibility) {
        // 只取一次初值，不让页面外层因为转场状态变化而重组
        Snapshot.withoutReadObservation {
            PageStage(PageStageRules.settled(reduced, transition.currentState, transition.targetState))
        }
    }
    val reducedNow by rememberUpdatedState(reduced)
    LaunchedEffect(stage, transition, lifecycle) {
        val states = snapshotFlow { Triple(transition.currentState, transition.targetState, reducedNow) }
        val resumed = lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.RESUMED) }
        val timeout = flow {
            emit(false)
            delay(PageStageRules.SETTLE_TIMEOUT_MILLIS)
            emit(true)
        }
        combine(states, resumed, timeout) { (current, target, r), entryResumed, timedOut ->
            PageStageRules.next(stage.settledState.value, r, current, target, entryResumed, timedOut)
        }.collect { (settledNow, leavingNow) ->
            stage.leavingState.value = leavingNow
            stage.settledState.value = settledNow
        }
    }
    // 这一页的转场还在走时记进全局计数：导航图的转场在所有页面的动画走完后才把当前状态推到目标状态，
    // 所以打开、收起的两页在整段转场里都算在内。离开组合（协程取消）时补上减一
    LaunchedEffect(transition) {
        var counted = false
        try {
            snapshotFlow { transition.currentState != transition.targetState }.collect { moving ->
                if (moving != counted) {
                    counted = moving
                    if (moving) PageTransitionCount.begin() else PageTransitionCount.end()
                }
            }
        } finally {
            if (counted) PageTransitionCount.end()
        }
    }
    return stage
}

/**
 * 当前页面打开的转场走完了没有。转场期间不做重活：打开相机、麦克风，订阅高频读数，画曲线……都等它变成 true，
 * 之前显示和完成后一样大小的占位（「—」、空曲线、取景框底色），换上真内容时版式不跳。
 *
 * ```
 * val settled by rememberPageSettled()
 * LaunchedEffect(gate.state.isReady, settled) { vm.setActive(gate.state.isReady && settled) }
 * ```
 * 导航图外面（预览、组件展示页）一直是 true。
 */
@Composable
fun rememberPageSettled(): State<Boolean> {
    val stage = LocalPageStage.current
    return remember(stage) { stage?.settledState ?: AlwaysTrue }
}

/**
 * 当前页面是不是正在离开（返回时收起、被新页面盖住）。离开期间页面还在画，相机画面这类内容可以先盖上占位，
 * 真正的释放等页面离开组合（转场结束）以后再做，不在转场中间做重活。导航图外面一直是 false。
 */
@Composable
fun rememberPageLeaving(): State<Boolean> {
    val stage = LocalPageStage.current
    return remember(stage) { stage?.leavingState ?: AlwaysFalse }
}

/**
 * 页面展开完以后才开始收集的 `collectAsStateWithLifecycle()`。转场期间一直是这个 StateFlow 现在的值
 * （ViewModel 的 `stateInScreen` 没人收集时是初始状态：完整的版式，读数是「—」），并且不订阅，
 * 所以 `WhileSubscribed` 后面的数据源、麦克风不会在转场中间打开，高频读数也不会让页面在转场中间逐帧重组。
 */
@Composable
fun <T> StateFlow<T>.collectAsStateWhenSettled(): State<T> {
    val settled by rememberPageSettled()
    val source: StateFlow<T> = if (settled) this else remember(this) { MutableStateFlow(value) }
    return source.collectAsStateWithLifecycle()
}

/**
 * 交给图表自己收集的流（曲线快照）：页面展开完以前换成空流，图表先画空的坐标格，展开完再接上真流。
 * 和 [collectAsStateWhenSettled] 一样，转场期间不订阅数据源。
 */
@Composable
fun <T> Flow<T>.whenSettled(): Flow<T> {
    val settled by rememberPageSettled()
    return if (settled) this else emptyFlow()
}

private object AlwaysTrue : State<Boolean> {
    override val value: Boolean get() = true
}

private object AlwaysFalse : State<Boolean> {
    override val value: Boolean get() = false
}

/** 圆角从 0 长到卡片圆角所需的「比整屏小多少」。 */
private val CornerRamp = 64.dp

/** 读圆角大小时假设的卡片尺寸（px），只对百分比圆角有影响。 */
private val CornerProbeSize = Size(400f, 400f)

/**
 * 打开页面的卡片：点它打开的页面从这张卡片展开，关闭时收回这里。
 *
 * - [key] 用目标页面的路由（`Routes.tool(id)`、`Routes.category(c)`、`Routes.dataSource(key)`），为 null 时什么也不做
 *   （例如还没实现的工具）。同一屏上不要有两张同键的卡片。
 * - [shape] 是卡片的形状（`ToolboxTheme.shapes.card` 这类圆角矩形），转场时页面的圆角从它的圆角开始变；
 *   [color] 是卡片的底色，展开的开头和收回的末尾由它铺满容器。
 * - 只给成格的卡片用；通栏的列表行、设置项和按钮不加，从那里打开的页面整屏滑入。
 * - 放在卡片修饰符链的最前面（在 clip、background、点击之前），这样整张卡片（连底色和形状）都参与变换。
 *   外边距（列表行之间的 padding）放在它前面，不算进卡片。
 */
fun Modifier.sharedCard(key: String?, shape: Shape, color: Color): Modifier =
    if (key == null) this else this then Modifier.composed {
        val transitions = LocalPageTransitions.current
        val page = LocalPageVisibilityScope.current
        if (transitions == null || page == null || ToolboxTheme.motion.reduced) return@composed Modifier
        val density = LocalDensity.current
        // 圆角按 dp 定义，和卡片大小无关；百分比圆角（胶囊）这里拿到的值不准，卡片不用那种形状
        val radiusPx = (shape as? CornerBasedShape)?.topStart?.toPx(CornerProbeSize, density) ?: 0f
        // 普通圆角（RoundedCornerShape）按平滑度 0 处理，转场里的圆角和卡片一样
        val smoothing = (shape as? SmoothCornerShape)?.smoothing ?: 0f
        DisposableEffect(transitions, key, radiusPx, smoothing, color) {
            transitions.addCard(key, radiusPx, smoothing, color)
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
                // 只缩放、不重排：容器的底色由页面那边的 cardCover 铺
                resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.FillWidth, Alignment.TopCenter),
                clipInOverlayDuringTransition = clip,
            ).onSizeChanged { transitions.cardResized(key, it.height.toFloat()) }
                .drawWithContent { if (!transitions.hidesCard(key)) drawContent() }
        }
    }

/**
 * 页面这一边：整页按卡片宽度缩放（不重排，页面再重也只是缩放绘制，见 [pagePicture]），盖在卡片上面，页面上再盖一层卡片的底色。
 * 打开时这层底色先盖掉卡片上的字，跟着退掉露出页面；关闭时先盖住页面，收到卡片大小再淡出，露出卡片上的字。
 * 由导航图给每个目的地加上；没有同键卡片时什么也不做。
 */
fun Modifier.sharedPage(key: String?): Modifier =
    if (key == null) this else this then Modifier.composed {
        val transitions = LocalPageTransitions.current
        val page = LocalPageVisibilityScope.current
        if (transitions == null || page == null || ToolboxTheme.motion.reduced) return@composed Modifier
        val rampPx = with(LocalDensity.current) { CornerRamp.toPx() }
        val transition = page.transition
        val moving = remember(transition) { { transition.currentState != transition.targetState } }
        // 只管打开：底色从全盖着到退完。收起时按框的大小算（PageCover）
        val opening = transition.animateFloat(
            transitionSpec = { tween(CoverOutMillis, delayMillis = PageFadeInMillis, easing = LinearEasing) },
            label = "cardCover",
        ) { if (it == EnterExitState.PreEnter) 1f else 0f }
        // 打开的头一小段，整页淡入盖掉卡片上的字
        val fadeIn = transition.animateFloat(
            transitionSpec = { tween(PageFadeInMillis, easing = LinearEasing) },
            label = "cardFade",
        ) { if (it == EnterExitState.PreEnter) 0f else 1f }
        val cover = remember(transitions, key, transition, opening, fadeIn) {
            PageCover(opening, fadeIn, closing = { transition.targetState != EnterExitState.Visible }) { transitions.closeDone(key, it) }
        }
        val frame = remember { PageFrameState() }
        val active = transitions.activeKey == key
        DisposableEffect(transitions, cover, active) {
            if (active) transitions.activeCover = cover
            onDispose { if (transitions.activeCover === cover) transitions.activeCover = null }
        }
        with(transitions.scope) {
            Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key, transitions.contentConfig),
                animatedVisibilityScope = page,
                // 淡入淡出都由 PageCover 管：交给转场的话，展开到一半返回时它会自己很快淡掉，和框对不上
                enter = EnterTransition.None,
                exit = ExitTransition.None,
                boundsTransform = transitions.boundsTransform,
                // 缩放、圆角和底色都由后面两个修饰符做，这里只把每帧的尺寸交给它们
                resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
                zIndexInOverlay = 1f,
                clipInOverlayDuringTransition = NoClip,
            ).onSizeChanged { cover.height = it.height.toFloat() }
                .graphicsLayer { alpha = if (transitions.activeKey == key) cover.pageAlpha else 1f }
                .pageFrame(transitions, key, rampPx, frame, cover)
                .pagePicture(moving)
        }
    }

/** 打开：页面（被底色盖着）淡入盖掉卡片上的字，然后底色退掉。 */
private const val PageFadeInMillis = 50
private const val CoverOutMillis = 130
