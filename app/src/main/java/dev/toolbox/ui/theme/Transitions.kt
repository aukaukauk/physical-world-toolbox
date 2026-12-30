package dev.toolbox.ui.theme

import android.os.Build
import android.view.RoundedCorner
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.core.perf.RefreshBoost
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
 * - 成格的卡片（首页的读数和分类色块、分类页的工具卡、数据源格子）和「记录」里的每一条：页面从那张卡片展开到整屏，关闭时收回卡片（容器变换）。
 *   卡片的底色先铺满容器、盖掉卡片上的字，再退掉露出页面，两边的字不重叠；圆角从卡片的圆角变成屏幕自己的圆角，铺满为止。
 *   位置、大小、形状各走各的，收回时先变回卡片的形状、再飞到位。下面那页往后退一点（[PageDepth]）、稍微压暗，页面走了它再慢慢回来。
 * - 其余（别处通栏的列表行、设置项、按钮和图标，以及找不到卡片时：配置变化后重建、卡片已经滚出屏幕）：
 *   整屏从右侧滑入，下面那页错开四分之一，压暗的程度和上面一样。
 * - 每一页各走各的（`PageLayers.kt`）：展开到一半能返回，从当时的位置和速度掉头，走平常收回的曲线；
 *   上一页还在收回时能点开别的卡片，两边同时动。
 * - 转场期间下面那页能点、不能滚动：卡片的位置在起步时就定了，一滚就对不上。
 * - 首页底部的导航栏（[pageBar]）只跟着首页一起退后，页面从它上面盖过去。只有卡片被它压着时，页面的框里再叠一份，打开时淡掉、收回时淡出来：卡片收回时一直在它下面。
 * - 转场里每帧只改图层的位置、缩放、透明度和裁剪，不重新排版，不用模糊和阴影；停下以后没有任何开销。
 *   整页和卡片先各画成一张图再缩放（`PageLayer.kt`），被页面挡住的卡片不画。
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
     * 卡片展开成页面、收回卡片。框拆成三样（见 [FrameSpring]）：中心在哪、多宽、高是宽的几倍，各用各的弹簧。
     * 比例照着系统打开应用的动画定。
     *
     * 展开：起步快，收尾放得很慢，不回弹。形状比大小慢一点，像先拉开、再长高。
     */
    private const val OpenDamping = 1.2f
    private const val OpenStiffness = 600f
    private const val OpenShapeDamping = 1.15f
    private const val OpenShapeStiffness = 440f

    /**
     * 收回：形状先变回卡片的样子，位置和大小慢半拍，看着是一张卡片飞回原处。落位时冲过头百分之一再回来。
     * 展开到一半就返回时也是这一条，只是起步的位置和速度不同。
     */
    private const val ClosePlaceDamping = 0.83f
    private const val CloseWidthDamping = 0.92f
    private const val CloseStiffness = 176f
    private const val CloseShapeDamping = 1.04f
    private const val CloseShapeStiffness = 386f

    /** 下面那页退后、回来：比上面那页慢，页面落回卡片以后它还在往回走一点。 */
    private const val DepthStiffness = 195f

    /** 下面那页退到最后时缩小多少。 */
    const val Recede = 0.05f

    /** 滑动时下面那页错开的比例。 */
    const val Parallax = 0.25f

    /** 压在下面那页上的颜色，两种转场一样。 */
    val Veil = Color(0x29000000)

    /** 转场结束后才出现的内容（相机画面）淡入、离开时盖回占位的时长。 */
    const val ContentFadeMillis = 150

    fun <T> slide(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(Spring.DampingRatioNoBouncy, SlideStiffness, visibilityThreshold)

    internal val ContainerOpen = opening<Rect>(BoundsThreshold, ShapeThreshold)
    internal val ContainerClose = closing<Rect>(BoundsThreshold, ShapeThreshold)

    /** 主读数区长大成全屏、缩回去：同样的弹簧，走的是「走了几成」。 */
    internal val PanelOpen = opening<FrameShare>(ShareThreshold, ShareThreshold)
    internal val PanelClose = closing<FrameShare>(ShareThreshold, ShareThreshold)

    internal val Depth: FiniteAnimationSpec<Float> = spring(Spring.DampingRatioNoBouncy, DepthStiffness, ShareThreshold)

    private fun <T> opening(bounds: Float, shape: Float): FrameSpring<T> {
        val body = FloatSpringSpec(OpenDamping, OpenStiffness, bounds)
        return FrameSpring(place = body, width = body, shape = FloatSpringSpec(OpenShapeDamping, OpenShapeStiffness, shape))
    }

    private fun <T> closing(bounds: Float, shape: Float): FrameSpring<T> = FrameSpring(
        place = FloatSpringSpec(ClosePlaceDamping, CloseStiffness, bounds),
        width = FloatSpringSpec(CloseWidthDamping, CloseStiffness, bounds),
        shape = FloatSpringSpec(CloseShapeDamping, CloseShapeStiffness, shape),
    )

    /** 整屏横向滑动，也当成一个框的移动。 */
    internal val SlideFrame = FloatSpringSpec(Spring.DampingRatioNoBouncy, SlideStiffness, BoundsThreshold)
        .let { FrameSpring<Rect>(place = it, width = it, shape = it) }

    /** 相机画面这类晚到的内容的淡入淡出；「减少动态效果」时直接切换。 */
    fun <T> contentFade(reduced: Boolean): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(ContentFadeMillis, easing = LinearEasing)
}

/** 框的位置和宽差到多少像素以内算到位。 */
private const val BoundsThreshold = 1f

/** 高宽比差多少算到位：整屏宽时高差一个像素。 */
private const val ShapeThreshold = 0.001f

/** 按「几成」走的差多少算到位：两千多像素高的屏幕上一个像素。 */
private const val ShareThreshold = 0.0005f

/**
 * 框的弹簧。一个框拆成中心、宽、高宽比四个数（[FrameVector]），中心用 [place]，宽用 [width]，高宽比用 [shape]。
 * 自带的 `spring<Rect>` 四条边只能同快同慢，做不出「先变形状、再飞到位」；中途被打断时和它一样带着速度接着走。
 */
internal class FrameSpring<T>(
    private val place: FloatSpringSpec,
    private val width: FloatSpringSpec,
    private val shape: FloatSpringSpec,
) : FiniteAnimationSpec<T> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<T, V>): VectorizedFiniteAnimationSpec<V> {
        @Suppress("UNCHECKED_CAST") // 用它的都是（中心 x、中心 y、宽、高宽比）四维
        return Vectorized(place, width, shape) as VectorizedFiniteAnimationSpec<V>
    }

    private class Vectorized(
        private val place: FloatSpringSpec,
        private val width: FloatSpringSpec,
        private val shape: FloatSpringSpec,
    ) : VectorizedFiniteAnimationSpec<AnimationVector4D> {

        override fun getValueFromNanos(
            playTimeNanos: Long,
            initialValue: AnimationVector4D,
            targetValue: AnimationVector4D,
            initialVelocity: AnimationVector4D,
        ) = AnimationVector4D(
            place.valueAt(playTimeNanos, initialValue.v1, targetValue.v1, initialVelocity.v1),
            place.valueAt(playTimeNanos, initialValue.v2, targetValue.v2, initialVelocity.v2),
            width.valueAt(playTimeNanos, initialValue.v3, targetValue.v3, initialVelocity.v3),
            shape.valueAt(playTimeNanos, initialValue.v4, targetValue.v4, initialVelocity.v4),
        )

        override fun getVelocityFromNanos(
            playTimeNanos: Long,
            initialValue: AnimationVector4D,
            targetValue: AnimationVector4D,
            initialVelocity: AnimationVector4D,
        ) = AnimationVector4D(
            place.getVelocityFromNanos(playTimeNanos, initialValue.v1, targetValue.v1, initialVelocity.v1),
            place.getVelocityFromNanos(playTimeNanos, initialValue.v2, targetValue.v2, initialVelocity.v2),
            width.getVelocityFromNanos(playTimeNanos, initialValue.v3, targetValue.v3, initialVelocity.v3),
            shape.getVelocityFromNanos(playTimeNanos, initialValue.v4, targetValue.v4, initialVelocity.v4),
        )

        override fun getDurationNanos(
            initialValue: AnimationVector4D,
            targetValue: AnimationVector4D,
            initialVelocity: AnimationVector4D,
        ): Long = maxOf(
            maxOf(
                place.getDurationNanos(initialValue.v1, targetValue.v1, initialVelocity.v1),
                place.getDurationNanos(initialValue.v2, targetValue.v2, initialVelocity.v2),
            ),
            width.getDurationNanos(initialValue.v3, targetValue.v3, initialVelocity.v3),
            shape.getDurationNanos(initialValue.v4, targetValue.v4, initialVelocity.v4),
        )
    }
}

/**
 * 弹簧在 [nanos] 这一刻的值。系统的弹簧只算到整毫秒，而 90 Hz 的一帧是 11.1 毫秒：展开最快时一毫秒要走十几个像素，
 * 每帧的距离就忽大忽小。剩下的零头按当时的速度补上。
 */
private fun FloatSpringSpec.valueAt(nanos: Long, from: Float, to: Float, velocity: Float): Float {
    val rest = nanos % NANOS_PER_MILLI
    val whole = getValueFromNanos(nanos - rest, from, to, velocity)
    return if (rest == 0L) whole else whole + getVelocityFromNanos(nanos - rest, from, to, velocity) * (rest / 1e9f)
}

private const val NANOS_PER_MILLI = 1_000_000L

/** 框在动画里的四个数：中心 x、中心 y、宽、高宽比。 */
internal val FrameVector: TwoWayConverter<Rect, AnimationVector4D> = TwoWayConverter(
    convertToVector = { AnimationVector4D(it.center.x, it.center.y, it.width, if (it.width > 0f) it.height / it.width else 0f) },
    convertFromVector = { v ->
        val w = v.v3 / 2f
        val h = w * v.v4
        Rect(v.v1 - w, v.v2 - h, v.v1 + w, v.v2 + h)
    },
)

/** 从一个框走到另一个框，三样各走了几成。起点会动（下面那页在退后、在滚动）时用它，不用记住起点。 */
internal data class FrameShare(val place: Float, val width: Float, val shape: Float) {
    val isFull: Boolean get() = place >= 1f && width >= 1f && shape >= 1f

    fun between(from: Rect, to: Rect): Rect {
        val a = FrameVector.convertToVector(from)
        val b = FrameVector.convertToVector(to)
        return FrameVector.convertFromVector(
            AnimationVector4D(lerp(a.v1, b.v1, place), lerp(a.v2, b.v2, place), lerp(a.v3, b.v3, width), lerp(a.v4, b.v4, shape)),
        )
    }

    companion object {
        val Closed = FrameShare(0f, 0f, 0f)
        val Full = FrameShare(1f, 1f, 1f)

        val Vector: TwoWayConverter<FrameShare, AnimationVector4D> = TwoWayConverter(
            convertToVector = { AnimationVector4D(it.place, it.place, it.width, it.shape) },
            convertFromVector = { FrameShare(it.v1, it.v3, it.v4) },
        )
    }
}

/**
 * 展开的框的圆角。[open] 是展开了几成：从卡片的圆角 [card] 变到屏幕自己的圆角 [screen]，留到铺满，最后一帧正好藏在屏幕的圆角后面。
 * 屏幕是直角（或者不知道，[screen] 为 0）时，比整屏小 [ramp] 以内才开始变直，不然铺满的那一下会跳。[lack] 是现在比整屏小多少。
 */
internal fun frameCorner(card: Float, screen: Float, open: Float, lack: Float, ramp: Float): Float =
    if (screen > 0f) lerp(card, screen, open.coerceIn(0f, 1f)) else card * (lack / ramp).coerceIn(0f, 1f)

/** 屏幕的圆角（px），四个角里最小的；有直角、窗口没占满屏幕、系统不说时为 0。 */
internal fun View.screenCorner(): Float {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0f
    val insets = rootWindowInsets ?: return 0f
    return ScreenCorners.minOf { insets.getRoundedCorner(it)?.radius ?: 0 }.toFloat()
}

@RequiresApi(Build.VERSION_CODES.S)
private val ScreenCorners = intArrayOf(
    RoundedCorner.POSITION_TOP_LEFT,
    RoundedCorner.POSITION_TOP_RIGHT,
    RoundedCorner.POSITION_BOTTOM_RIGHT,
    RoundedCorner.POSITION_BOTTOM_LEFT,
)

/**
 * 转场的公共状态：屏幕上的各页（[PageLayers]）和它们里面登记过的卡片。由导航图创建，通过 [LocalPageTransitions] 提供。
 */
@Stable
class PageTransitions(keepsWhenCovered: (key: String?) -> Boolean = { false }) {
    /** 登记过的卡片：页面 id → 键 → 卡片（后登记的在后面）。只在主线程读写。 */
    private val cards = HashMap<String, HashMap<String, ArrayList<PageCard>>>()

    internal val layers = PageLayers(findBar = { bars[it]?.bounds?.invoke() }, keepsWhenCovered = keepsWhenCovered, findCard = ::card)
    internal val canvases = PageCanvases()

    /** 页面的底色，垫在退后的页下面。 */
    internal var background = Color.Transparent

    /** 各页底部的浮动栏：页面 id → 栏。由 [pageBar] 登记。 */
    internal val bars = HashMap<String, PageBar>()

    /** [pageId] 这一页里键是 [key] 的卡片。两页上可以有同键的卡片（首页的读数和分类页的磁贴），所以要带上是哪一页。 */
    internal fun card(pageId: String, key: String): PageCard? = cards[pageId]?.get(key)?.lastOrNull { it.shown() }

    /**
     * 一页里有两张卡片打开同一个 [route] 时用（首页的电量和电池温度）：键不能重复，后一张用自己的 [cardKey] 登记，
     * 点它时先调这个，页面就从它展开、也收回到它那里。
     */
    fun openFrom(route: String, cardKey: String) = layers.pick(route, cardKey)

    internal fun addCard(pageId: String, key: String, card: PageCard) {
        cards.getOrPut(pageId) { HashMap() }.getOrPut(key) { ArrayList(1) } += card
    }

    internal fun removeCard(pageId: String, key: String, card: PageCard) {
        val page = cards[pageId] ?: return
        page[key]?.let {
            it -= card
            if (it.isEmpty()) page -= key
        }
        if (page.isEmpty()) cards -= pageId
    }
}

/** 包住导航图的转场状态；导航图外面（组件展示页、预览）为 null，这时 [sharedCard] 什么也不做。 */
val LocalPageTransitions = staticCompositionLocalOf<PageTransitions?> { null }

/** 这里面的 [sharedCard] 露没露着。留着但没放出来的内容（首页没切到的页签）提供 false。 */
val LocalCardsShown = staticCompositionLocalOf<() -> Boolean> { { true } }

/** 当前是哪一页，由导航图给每个页面提供。 */
val LocalPageLayer = staticCompositionLocalOf<PageLayer?> { null }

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
 * 自己的转场开始时加一，走完或页面离开组合时减一。主面板放大到全屏、收回（`FullPanelLayer`）也算一个。给「等转场都结束再做」的主线程重活用（相机的延后释放）。
 * 只在主线程读写。
 */
object PageTransitionCount {
    /** 正在转场的页面数；0 表示没有页面在动。 */
    var running: Int = 0
        private set

    /** 等到没有页面在动。要动窗口、要占住主线程一阵的事先等它。 */
    suspend fun awaitIdle() {
        while (running > 0) delay(IDLE_CHECK_MILLIS)
    }

    private const val IDLE_CHECK_MILLIS = 50L

    internal fun begin() {
        running++
        RefreshBoost.motions(running)
    }

    internal fun end() {
        if (running > 0) running--
        RefreshBoost.motions(running)
    }
}

/**
 * [PageStage] 的判定（纯函数，有单元测试）。[EnterExitState] 是页面自己的进出场状态（[PageLayer]）：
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
 * 导航图给每个页面建 [PageStage]（见 `core/nav/PageHost.kt`）。
 * [layer] 是转场里的这一页，[lifecycle] 是页面（返回栈条目）的生命周期。
 *
 * 第一次组合时就判断一次，冷启动、恢复、「减少动态效果」的页面第一帧就是 settled；之后在协程里跟着转场状态更新，
 * 不让页面本身因此重组。
 */
@Composable
fun rememberPageStage(layer: PageLayer, lifecycle: Lifecycle): PageStage {
    val reduced = ToolboxTheme.motion.reduced
    val stage = remember(layer) {
        // 只取一次初值，不让页面外层因为转场状态变化而重组
        Snapshot.withoutReadObservation {
            PageStage(PageStageRules.settled(reduced, layer.current, layer.target))
        }
    }
    val reducedNow by rememberUpdatedState(reduced)
    LaunchedEffect(stage, layer, lifecycle) {
        val states = snapshotFlow { Triple(layer.current, layer.target, reducedNow) }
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
    // 这一页的转场还在走时记进全局计数。上面那页走完以后下面那页才算到了目标状态，
    // 所以打开、收起的两页在整段转场里都算在内。离开组合（协程取消）时补上减一
    LaunchedEffect(layer) {
        var counted = false
        try {
            snapshotFlow { layer.current != layer.target }.collect { moving ->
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
 * 现在一页都没在动。和 [rememberPageSettled] 不同，它会变回 false：给盖在下面、转场里一直露着的页（首页）用，
 * 打开和收回的途中不刷新读数，画面停在最后的样子，停稳了再接着刷新。导航图外面一直是 true。
 */
@Composable
fun rememberPagesStill(): State<Boolean> {
    val transitions = LocalPageTransitions.current ?: return remember { AlwaysTrue }
    return remember(transitions) { derivedStateOf { transitions.layers.all.none { it.moving } } }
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
