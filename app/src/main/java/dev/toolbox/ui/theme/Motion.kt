package dev.toolbox.ui.theme

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.MIN_FRAME_INTERVAL_NANOS
import dev.toolbox.core.source.NO_FRAME
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/*
 * 动效分三类（PRD「设计语言 · 动效」）：
 *
 * - 控件和版面：位置、大小、形状的变化都用弹簧，一共三种（[ToolboxSprings]）。弹簧被打断时带着当前速度转向新目标，
 *   连点、按下又松开、拖到一半松手都不会顿一下再从零速度起步。颜色不回弹，用 150 ms 的短补间。
 * - 读数：组件自己动，只能是因为数据变了、状态变了，或者在等人做动作。数字直接换，不滚动；曲线照原始数据画，不加过渡。
 *   一秒来几次以内的读数，图形用不回弹的弹簧接上（[ToolboxMotion.readingSettle]）；一秒来几十次的逐帧靠近
 *   （`ui/components` 的 glide）；气泡、表盘、游标按帧求平滑轨迹（[rememberTrajectoryValue]），不再加过渡。
 *   第一次有读数时，图形从停着的样子走到位（[ToolboxMotion.arrive]），各页一样。
 * - 等待：静止。只有等人把东西凑过来时（NFC 圆环）才轻轻起伏。没有一直闪、一直转的装饰。
 * - 页面转场（打开、关闭工具）在 Transitions.kt。
 *
 * 系统关闭动画（开发者选项或无障碍里的「移除动画」，表现为 animator duration scale = 0）时，
 * 全部动画和过渡都关掉。唯一的判断来源是 [ToolboxMotion.reduced]，由 ToolboxTheme 统一提供。
 * 用这里的 spec 和 [rememberLoopProgress] 写动画，就自动遵守这条规则。
 */

/**
 * 缓动曲线，数值和原型的 CSS 一致。原型里控件的回弹曲线（`cubic-bezier(.34, 1.56, .64, 1)` 这类）
 * 换成了弹簧（[ToolboxSprings]），这里只剩不回弹的。
 */
object ToolboxEasing {
    /** CSS `ease`，原型里颜色过渡的默认曲线。 */
    val Ease: Easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

    /** CSS `ease-in-out`，环境动画用。 */
    val EaseInOut: Easing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

    /** CSS `ease-out`，读数柱子的高度过渡用。 */
    val EaseOut: Easing = CubicBezierEasing(0f, 0f, 0.58f, 1f)

    /** 匀速，读数跟随（气泡位置、表盘角度）用。 */
    val Linear: Easing = LinearEasing
}

/**
 * 控件动效的弹簧：阻尼比（1 = 不回弹，越小回弹越多）和刚度（越大越快）。
 * 换算成体感：刚度 400 的临界阻尼弹簧约 200 ms 走完九成，刚度 1400 约 100 ms。
 */
object ToolboxSprings {
    /** 按下：很硬、不回弹，手指一碰就缩下去。 */
    const val PressDamping = 1f
    const val PressStiffness = 1400f

    /** 松开：带一点回弹地弹回原大小（约 1% 的过冲）。和 [PressDamping] 是一对，只给按下反馈用。 */
    const val ReleaseDamping = 0.55f
    const val ReleaseStiffness = 600f

    /** 利落：小东西的位移和缩放，选中块滑动、开关、按钮变形。轻微回弹（走过头不到 2%）。 */
    const val SnappyDamping = 0.8f
    const val SnappyStiffness = 500f

    /** 分段切换和底部导航栏的选中块：比 [SnappyDamping] 软一点、弹一点（点一下走过头约 3%），像一块有重量的东西滑过去。 */
    const val PillDamping = 0.75f
    const val PillStiffness = 380f

    /** 平顺：大块内容，卡片进出、展开收起、把别的内容顶开、列表补位。不回弹，整块内容来回晃很难看。 */
    const val SmoothDamping = 1f
    const val SmoothStiffness = 500f

    /** 读数的图形接上新值：不回弹，约 0.25 秒走到。读数一秒来一次时看着是连着走的，不是走一下停一下。 */
    const val ReadingStiffness = 300f

    /** 第一次有读数，图形走到位：不回弹，约 0.35 秒停稳。 */
    const val ArriveStiffness = 400f
}

/** 时长，单位毫秒。只剩颜色和读数用补间；控件的位移、缩放、形状见 [ToolboxSprings]。 */
object ToolboxDurations {
    /** 控件颜色过渡：分段切换、按钮变色。短，手指一离开颜色就到位。 */
    const val ControlColor = 150

    /** 整块颜色的状态反馈，例如水平仪调平后仪表区反色。 */
    const val StateChange = 250

    /** 底部操作行升起、落下时的淡入淡出。 */
    const val BarFade = 150

    /** 同一位置换内容：旧内容淡出。 */
    const val ContentFadeOut = 60

    /** 同一位置换内容：新内容淡入。 */
    const val ContentFadeIn = 110

    /** 同一位置换两块内容：旧的淡出到这时新的就开始淡入，中间不空一拍，全程 150 ms。 */
    const val ContentFadeLag = 40

    /** 等着的读数到了：直接淡入，不等别的。只是免得硬跳出来，短到不觉得慢。 */
    const val ReadingIn = 100

    /** 列表项、插进版面的一块内容出现和消失时的淡入淡出。 */
    const val ItemFade = 150

    /** 定位成功：地球从现在的朝向转到所在的位置。 */
    const val GlobeTurn = 800

    /** 同一批东西换一种看法（天空图 ↔ 地球）：每一颗都要让人跟得上。 */
    const val ViewMorph = 450

    /** 贴屏取色：摄像头周围的一圈暗下去、亮回来。测量按它留了等待时间，改长了要一起改 `LampEngine.SETTLE`。 */
    const val LampSpot = 200

    /** 贴屏取色：颜色从屏幕上沿涌出、铺满整屏。 */
    const val ColorPour = 780

    /** 整块面板换状态色时从中心铺开（水平仪调平）。 */
    const val StatePour = 340

    /** 贴屏取色：铺满的颜色收成一张色卡。 */
    const val ColorFold = 600
}

/**
 * 动画规格。每个函数在「减少动态效果」打开时都返回 [snap]，所以只要用这里的规格，调用方不用自己判断。
 * 通过 [ToolboxTheme.motion] 取用：
 *
 * ```
 * val bg by animateColorAsState(target, ToolboxTheme.motion.controlColor())
 * ```
 */
@Immutable
class ToolboxMotion(
    /** 系统关闭了动画。为 true 时所有规格都是瞬间完成，环境动画静止。 */
    val reduced: Boolean,
) {
    /** 控件：选中块滑动、开关、按钮变形等小东西的位移 / 缩放，弹簧，轻微回弹。 */
    fun <T> control(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(ToolboxSprings.SnappyDamping, ToolboxSprings.SnappyStiffness, visibilityThreshold)

    /** 按下缩放：硬弹簧、不回弹（[dev.toolbox.ui.components.PressScaleIndication]）。 */
    fun <T> pressDown(): FiniteAnimationSpec<T> = spring(ToolboxSprings.PressDamping, ToolboxSprings.PressStiffness)

    /** 松开恢复：软一点的弹簧，带一点回弹。 */
    fun <T> pressRelease(): FiniteAnimationSpec<T> = spring(ToolboxSprings.ReleaseDamping, ToolboxSprings.ReleaseStiffness)

    /** 控件：颜色过渡（分段选中、按钮变色），不回弹（颜色回弹没有意义），150 ms。 */
    fun <T> controlColor(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ControlColor, ToolboxEasing.Ease)

    /** 状态反馈：整块换色，250 ms。 */
    fun <T> stateChange(): FiniteAnimationSpec<T> = spec(ToolboxDurations.StateChange, ToolboxEasing.Ease)

    /** 贴屏取色时摄像头周围的一圈放大、缩小、换颜色。 */
    fun <T> lampSpot(): FiniteAnimationSpec<T> = spec(ToolboxDurations.LampSpot, ToolboxEasing.EaseOut)

    /** 测出的颜色涌出、铺满整屏：开头快，越来越慢。 */
    fun <T> colorPour(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ColorPour, ToolboxEasing.EaseOut)

    /** 整块面板换状态色时从中心铺开、收回。 */
    fun <T> statePour(): FiniteAnimationSpec<T> = spec(ToolboxDurations.StatePour, ToolboxEasing.EaseOut)

    /** 铺满的颜色收成一张色卡。 */
    fun <T> colorFold(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ColorFold, ToolboxEasing.EaseInOut)

    /**
     * 读数的图形接上新值：弹簧，不回弹，新值来时带着现在的速度接着走。给一秒来几次以内的读数用（速度、信号、步数）。
     * 传感器驱动的气泡、表盘、游标不用它：它们拿的是平滑后的轨迹，按帧求值（[rememberTrajectoryValue]），
     * 再加一层过渡只会让指针落后于手。
     */
    fun <T> readingSettle(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(ToolboxSprings.SmoothDamping, ToolboxSprings.ReadingStiffness, visibilityThreshold)

    /** 刚有读数：指针、表盘、柱子从停着的样子走到位，不回弹。之后直接跟着读数走，不再用它。 */
    fun <T> arrive(): FiniteAnimationSpec<T> = spring(ToolboxSprings.SmoothDamping, ToolboxSprings.ArriveStiffness)

    /** 读数从有到没有、从一种内容换成另一种：旧的先淡出。平时数字跳动不用它，否则读数会慢半拍。 */
    fun <T> valueOut(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ContentFadeOut, ToolboxEasing.Ease)

    /** 和 [valueOut] 成对：新的再淡入。 */
    fun <T> valueIn(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ContentFadeIn, ToolboxEasing.EaseOut)

    /** 等着的读数到了（原来是空白或「—」）：立刻淡入，前面没有 [valueOut]。 */
    fun <T> readingIn(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ReadingIn, ToolboxEasing.EaseOut)

    /** 演示一个计算过程：匀速走完 [durationMillis]，每一步自己在里面安排快慢。 */
    fun <T> walkthrough(durationMillis: Int): FiniteAnimationSpec<T> = spec(durationMillis, ToolboxEasing.Linear)

    /** 地球转到所在的位置：慢慢起步、慢慢停下。 */
    fun <T> globeTurn(): FiniteAnimationSpec<T> = spec(ToolboxDurations.GlobeTurn, ToolboxEasing.EaseInOut)

    /** 同一批东西换一种看法时，从旧位置移到新位置。 */
    fun <T> viewMorph(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ViewMorph, ToolboxEasing.EaseInOut)

    /**
     * 底部卡片升起：整张从屏幕下沿外面滑上来，不淡入、不回弹。
     *
     * @param below 卡片下沿到屏幕下沿还有多远（像素），动画开始时问一次。
     */
    fun sheetEnter(below: () -> Int): EnterTransition =
        if (reduced) EnterTransition.None else slideInVertically(layoutChange(IntOffset.VisibilityThreshold)) { it + below() }

    /** 底部卡片收起：整张滑出屏幕下沿，和 [sheetEnter] 是一对。拖下去关掉时也走它，见 `ToolSheet`。 */
    fun sheetExit(below: () -> Int): ExitTransition =
        if (reduced) ExitTransition.None else slideOutVertically(layoutChange(IntOffset.VisibilityThreshold)) { it + below() }

    /** 底部操作行出现：上移 40 dp 并淡入，不回弹。 */
    @Composable
    fun barEnter(): EnterTransition {
        if (reduced) return EnterTransition.None
        val offset = with(LocalDensity.current) { 40.dp.roundToPx() }
        return slideInVertically(layoutChange(IntOffset.VisibilityThreshold)) { offset } +
            fadeIn(tween(ToolboxDurations.BarFade, easing = ToolboxEasing.Ease))
    }

    /** 底部操作行收起：下移并淡出。 */
    @Composable
    fun barExit(): ExitTransition {
        if (reduced) return ExitTransition.None
        val offset = with(LocalDensity.current) { 40.dp.roundToPx() }
        return slideOutVertically(layoutChange(IntOffset.VisibilityThreshold)) { offset } +
            fadeOut(tween(ToolboxDurations.BarFade, easing = ToolboxEasing.Ease))
    }

    // ── 版面变化：内容出现、消失、换一种状态、列表项增删 ──

    /** 版面尺寸变化（展开、收起、被顶开）：弹簧，不回弹。给 `animateContentSize` 和下面几个过渡用。 */
    fun <T> layoutChange(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(ToolboxSprings.SmoothDamping, ToolboxSprings.SmoothStiffness, visibilityThreshold)

    /**
     * 插进版面的一块内容出现（提示条、状态条、展开的详情）：从上往下展开高度并淡入，下面的内容被平滑地顶开。
     * 配 [collapseExit] 用在 `AnimatedVisibility` 上。读数在阈值附近抖动触发的提示要先加回差，否则会一直开合。
     *
     * @param fromHeight 高度从多少像素开始长，一般是 0。容器自己在内容上方多占了一截不算进版面的地方时
     *   （给浮动元素的阴影留的 `Modifier.haloRoom()`）传那一截的高度：否则高度先长完那一截，版面才开始动，慢半拍。
     */
    fun expandEnter(fromHeight: Int = 0): EnterTransition =
        if (reduced) {
            EnterTransition.None
        } else {
            expandVertically(layoutChange(IntSize.VisibilityThreshold), expandFrom = Alignment.Top) { fromHeight } +
                fadeIn(tween(ToolboxDurations.ItemFade, easing = ToolboxEasing.Ease))
        }

    /**
     * 插进版面的一块内容消失：淡出并收起高度。
     *
     * @param toHeight 高度收到多少像素为止，和 [expandEnter] 的 `fromHeight` 是一对。
     */
    fun collapseExit(toHeight: Int = 0): ExitTransition =
        if (reduced) {
            ExitTransition.None
        } else {
            shrinkVertically(layoutChange(IntSize.VisibilityThreshold), shrinkTowards = Alignment.Top) { toHeight } +
                fadeOut(tween(ToolboxDurations.ItemFade, easing = ToolboxEasing.Ease))
        }

    /**
     * 同一个位置换内容（加载中 → 列表、权限提示 → 读数区、一种模式 → 另一种）：旧的淡出一大半时新的开始淡入，
     * 容器尺寸用 [layoutChange] 过渡。给 `AnimatedContent(transitionSpec = { motion.contentSwap() })` 用。
     * `contentKey` 要按「状态的种类」取，不要让每秒变一次的读数、计时文字触发过渡。
     */
    fun contentSwap(): ContentTransform {
        if (reduced) {
            return ContentTransform(
                targetContentEnter = EnterTransition.None,
                initialContentExit = ExitTransition.None,
                sizeTransform = SizeTransform(clip = false) { _, _ -> snap() },
            )
        }
        return ContentTransform(
            targetContentEnter = fadeIn(
                tween(ToolboxDurations.ContentFadeIn, delayMillis = ToolboxDurations.ContentFadeLag, easing = ToolboxEasing.EaseOut),
            ),
            initialContentExit = fadeOut(tween(ToolboxDurations.ContentFadeOut, easing = ToolboxEasing.Ease)),
            sizeTransform = SizeTransform(clip = false) { _, _ -> layoutChange(IntSize.VisibilityThreshold) },
        )
    }

    /**
     * 一页里往里走一层、退回来（列表 ↔ 详情，`ToolScaffold` 的 depth）：同 [contentSwap]，但高度直接换成新内容的。
     * 列表和详情的高度差得多，高度慢慢变的话滚动范围也跟着慢慢变，退回列表时没法马上回到原来的地方。
     */
    fun pageSwap(): ContentTransform {
        val swap = contentSwap()
        return ContentTransform(
            targetContentEnter = swap.targetContentEnter,
            initialContentExit = swap.initialContentExit,
            sizeTransform = SizeTransform(clip = false) { _, _ -> snap() },
        )
    }

    /**
     * 同一个位置换两块**底色相同**的内容（权限提示和读数区都是分类色底）：新的盖在旧的上面淡入，旧的等新的完全不透明再拿掉，
     * 容器尺寸用 [layoutChange] 过渡、过渡中按当前尺寸裁切。[contentSwap] 换的中间两块都半透明，两块同色的大色块之间会闪一下页面底色，
     * 这种地方用这个。一般经 `PanelSwap`（ui/components）用。
     */
    fun swapOver(): ContentTransform {
        if (reduced) return contentSwap()
        return ContentTransform(
            targetContentEnter = fadeIn(tween(ToolboxDurations.ContentFadeIn, easing = ToolboxEasing.EaseOut)),
            initialContentExit = fadeOut(snap(ToolboxDurations.ContentFadeIn)),
            sizeTransform = SizeTransform(clip = true) { _, _ -> layoutChange(IntSize.VisibilityThreshold) },
        )
    }

    /** 主读数区长大成全屏（`FullPanel`）：和卡片展开成页面同一根弹簧，不回弹。 */
    fun panelOpen(): FiniteAnimationSpec<Float> = spring(ToolboxSprings.SmoothDamping, PageMotion.ContainerSlowStiffness, PANEL_THRESHOLD)

    /** 全屏缩回主读数区：和页面收回卡片同一根弹簧。 */
    fun panelClose(): FiniteAnimationSpec<Float> = spring(ToolboxSprings.SmoothDamping, PageMotion.ContainerCloseStiffness, PANEL_THRESHOLD)

    /** 列表项补位（别的项增删、重排后滑到新位置）：弹簧，不回弹。 */
    fun itemPlacement(): FiniteAnimationSpec<IntOffset> = layoutChange(IntOffset.VisibilityThreshold)

    /** 列表项出现、消失的淡入淡出。 */
    fun itemFade(): FiniteAnimationSpec<Float> = spec(ToolboxDurations.ItemFade, ToolboxEasing.Ease)

    /**
     * 不是 Lazy 布局的一组东西重排、变大小时滑到新位置（`LookaheadScope` + `Modifier.animateBounds` 的 boundsTransform）：
     * 和列表项补位同一个弹簧。
     */
    fun boundsChange(): BoundsTransform = BoundsTransform { _, _ -> layoutChange(Rect.VisibilityThreshold) }

    /** 整页内容淡入。 */
    fun fadeEnter(durationMillis: Int = 300): EnterTransition =
        if (reduced) EnterTransition.None else fadeIn(tween(durationMillis, easing = ToolboxEasing.EaseOut))

    /** 整页内容淡出。 */
    fun fadeExit(durationMillis: Int = 200): ExitTransition =
        if (reduced) ExitTransition.None else fadeOut(tween(durationMillis, easing = ToolboxEasing.EaseOut))

    private fun <T> spec(durationMillis: Int, easing: Easing): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(durationMillis, easing = easing)

    private fun <T> spring(dampingRatio: Float, stiffness: Float, visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        if (reduced) snap() else androidx.compose.animation.core.spring(dampingRatio, stiffness, visibilityThreshold)

    private companion object {
        /** 全屏长到哪了（0 到 1）差多少算到位：两千多像素高的屏幕上不到半个像素。 */
        const val PANEL_THRESHOLD = 0.0002f
    }
}

/**
 * 环境动画的时钟：返回 0 → 1 循环的进度，周期 [periodMillis]。
 * 「减少动态效果」打开时返回 null，调用方应画静止的样子（原型里就是不加 transform 的初始状态）。
 *
 * 在绘制阶段读取 `.value`（例如在 Canvas 或 graphicsLayer 的 lambda 里），这样每帧只重绘不重组。
 */
@Composable
fun rememberLoopProgress(periodMillis: Int): State<Float>? {
    if (ToolboxTheme.motion.reduced) return null
    val transition = rememberInfiniteTransition(label = "ambient")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(periodMillis, easing = LinearEasing), RepeatMode.Restart),
        label = "ambient-progress",
    )
}

/**
 * 平滑读数的图形位置：在每个显示帧的帧时间上求 [trajectory] 的值（见 `core.measure.Trajectory`）。
 *
 * ViewModel 每秒最多给 60 份轨迹，这里在它们之间每帧求值：120 Hz 屏幕上气泡、表盘、游标每帧都动，又不比数据多一点
 * 滞后（不是在两个值之间补动画，是滤波器本来就会这么走）。轨迹停稳后不再按帧醒来。
 * 「减少动态效果」打开时不按帧补，只在每份新轨迹到来时求一次值。
 *
 * [trajectory] 在快照里读（通常是 `{ flow.value }`），返回的 State 应在绘制阶段读，这样每帧只重绘不重组。
 */
@Composable
fun <T> rememberTrajectoryValue(trajectory: () -> Trajectory<T>?): State<T?> {
    val value = remember { mutableStateOf<T?>(null) }
    val latest by rememberUpdatedState(trajectory)
    val reduced = ToolboxTheme.motion.reduced
    LaunchedEffect(reduced) {
        // 等帧的任务只在静止后重启。连续读数更新下一帧采用的轨迹，免去每次取消、再挂起一次。
        var active: Trajectory<T>? = null
        var frames: Job? = null
        snapshotFlow { latest() }.collect { current ->
            active = current
            when {
                current == null -> {
                    frames?.cancel()
                    frames = null
                    value.value = null
                }
                reduced -> value.value = current.at(System.nanoTime())
                frames?.isActive != true -> frames = launch(start = CoroutineStart.UNDISPATCHED) {
                    while (true) {
                        // Choreographer 的帧时间和 System.nanoTime() 同一个基准。
                        val time = withFrameNanos { it }
                        val track = active ?: break
                        value.value = track.at(time)
                        if (track.isSettled(time)) break
                    }
                }
            }
        }
    }
    return value
}

/**
 * 把循环进度换算成 CSS 里 `0%, 100% { A } 50% { B }` 这种往返关键帧的插值比例（0 = A，1 = B），
 * 每半程各用一次 [easing]，和浏览器的行为一致。
 * [phase] 是相位偏移（以周期为单位），对应 CSS 的 animation-delay：负延迟 −0.3 s / 0.9 s 周期 → phase = 0.3 / 0.9。
 */
fun pingPong(progress: Float, phase: Float = 0f, easing: Easing = ToolboxEasing.EaseInOut): Float {
    var p = (progress + phase) % 1f
    if (p < 0f) p += 1f
    return if (p < 0.5f) easing.transform(p * 2f) else 1f - easing.transform((p - 0.5f) * 2f)
}

/**
 * 读系统的 animator duration scale，并在设置变化时更新。为 0 表示用户关闭了动画。
 * 预览环境里读不到系统设置，固定返回 false。
 */
@Composable
internal fun rememberSystemReducedMotion(): Boolean {
    if (LocalInspectionMode.current) return false
    val resolver = LocalContext.current.applicationContext.contentResolver
    var reduced by remember(resolver) { mutableStateOf(readAnimatorScale(resolver) == 0f) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = readAnimatorScale(resolver) == 0f
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
            false,
            observer,
        )
        // 注册前后设置可能刚好变了，再读一次
        reduced = readAnimatorScale(resolver) == 0f
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return reduced
}

private fun readAnimatorScale(resolver: android.content.ContentResolver): Float =
    Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
