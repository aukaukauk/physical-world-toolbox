package dev.toolbox.ui.theme

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.ui.geometry.Rect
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
 * - 从卡片打开：页面从那张卡片的位置和大小展开到整屏（容器变换）。圆角从卡片的圆角变成直角，卡片的颜色被页面盖住，
 *   页面内容按卡片宽度缩小后淡入。关闭时反过来，页面收回卡片里。
 * - 找不到卡片（应用刚启动的第一页、配置变化后重建、卡片已经滚出屏幕）：整屏横向滑动，下面那页错开四分之一并稍微压暗。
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

    /** 卡片 ↔ 页面的容器变换：轻微欠阻尼（约 1% 的回弹，看不出来，但落位更利落）。 */
    val ContainerStiffness = 380f
    const val ContainerDamping = 0.9f

    /** 滑动时下面那页错开的比例。 */
    const val Parallax = 0.25f

    /** 滑动时压在下面那页上的颜色。 */
    val Veil = Color(0x14000000)

    /** 转场结束后才出现的内容（相机画面）淡入、离开时盖回占位的时长。 */
    const val ContentFadeMillis = 150

    fun <T> slide(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(Spring.DampingRatioNoBouncy, SlideStiffness, visibilityThreshold)

    fun <T> container(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(ContainerDamping, ContainerStiffness, visibilityThreshold)

    /** 相机画面这类晚到的内容的淡入淡出；「减少动态效果」时直接切换。 */
    fun <T> contentFade(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(ContentFadeMillis, easing = LinearEasing)

    internal val SlideOffset: FiniteAnimationSpec<IntOffset> = slide(IntOffset.VisibilityThreshold)
}

/**
 * 转场的公共状态：[SharedTransitionScope]（包住导航图的 SharedTransitionLayout）和当前组合里登记过的卡片。
 * 由导航图创建，通过 [LocalPageTransitions] 提供。
 */
@Stable
class PageTransitions(internal val scope: SharedTransitionScope) {

    /** 当前组合里带 [sharedCard] 的卡片：键 → 个数、圆角（px）、圆角的平滑度。只在主线程读写。 */
    private val cardCounts = HashMap<String, Int>()
    private val cardRadii = HashMap<String, Float>()
    private val cardSmoothings = HashMap<String, Float>()

    /** SharedTransitionLayout 的宽度（px），用来按页面缩小的程度算圆角。 */
    internal var rootWidth: Float = 0f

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

    internal fun addCard(key: String, radiusPx: Float, smoothing: Float) {
        cardCounts[key] = (cardCounts[key] ?: 0) + 1
        cardRadii[key] = radiusPx
        cardSmoothings[key] = smoothing
    }

    internal fun removeCard(key: String) {
        val left = (cardCounts[key] ?: 0) - 1
        if (left > 0) cardCounts[key] = left else cardCounts.remove(key)
    }

    internal fun cardRadius(key: String): Float = cardRadii[key] ?: 0f

    internal fun cardSmoothing(key: String): Float = cardSmoothings[key] ?: 0f

    internal val boundsTransform = BoundsTransform { _, _ -> PageMotion.container(Rect.VisibilityThreshold) }

    internal fun clipFor(key: String, rampPx: Float): SharedTransitionScope.OverlayClip = MorphClip(key, rampPx)

    /**
     * 容器的圆角：按当前边界比整屏窄了多少插值，整屏时为 0（直角），窄了 [rampPx] 以上就是卡片的圆角。
     * 卡片和页面两边用同一个公式，所以在同一个边界上圆角一致；读的是每帧的边界，不触发重组。
     * 圆角和卡片的形状一样是平滑圆角（平滑度取卡片形状的），收回卡片的最后一帧和卡片自己的轮廓完全重合，不会跳一下。
     */
    private inner class MorphClip(private val key: String, private val rampPx: Float) : SharedTransitionScope.OverlayClip {
        private val path = SmoothRoundRectPath()

        override fun getClipPath(
            sharedContentState: SharedTransitionScope.SharedContentState,
            bounds: Rect,
            layoutDirection: LayoutDirection,
            density: Density,
        ): Path {
            val shrink = (rootWidth - bounds.width).coerceAtLeast(0f)
            val t = if (rampPx > 0f) (shrink / rampPx).coerceIn(0f, 1f) else 1f
            val radius = cardRadius(key) * t
            return path.update(bounds.left, bounds.top, bounds.right, bounds.bottom, radius, cardSmoothing(key))
        }
    }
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
        // 普通圆角（RoundedCornerShape）按平滑度 0 处理，转场里的圆角和卡片一样
        val smoothing = (shape as? SmoothCornerShape)?.smoothing ?: 0f
        DisposableEffect(transitions, key, radiusPx, smoothing) {
            transitions.addCard(key, radiusPx, smoothing)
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
