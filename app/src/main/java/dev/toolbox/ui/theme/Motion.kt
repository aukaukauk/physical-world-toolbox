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
import dev.toolbox.core.source.minFrameIntervalNanos
import kotlinx.coroutines.flow.collectLatest

/*
 * 动效分三类（PRD「设计语言 · 动效」）：
 *
 * - 控件：按钮按下、标签切换、说明卡弹出、录制按钮变形。用弹簧（[ToolboxSprings]），不用固定时长的补间：
 *   弹簧被打断时带着当前速度转向新目标，连点、按下又松开、拖到一半松手都不会顿一下再从零速度起步。
 *   位移和缩放带一点回弹；颜色不回弹，用 150 ms 的短补间。
 * - 读数：数字、频谱、电平条。不回弹，90–130 ms，如实跟随数据。气泡、表盘、游标按帧求平滑轨迹
 *   （[rememberTrajectoryValue]），不再加过渡。
 * - 环境：首页分类色块上的小图形。持续循环的慢动画。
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

    /** 松开：带一点回弹地弹回原大小（约 1% 的过冲）。 */
    const val ReleaseDamping = 0.55f
    const val ReleaseStiffness = 600f

    /** 控件的位移和缩放：选中块滑动、说明卡升起。轻微回弹。 */
    const val ControlDamping = 0.8f
    const val ControlStiffness = 500f

    /** 主操作按钮变形（圆角 30 → 20）：回弹比一般控件明显，原型的 cubic-bezier(.34, 1.56, .64, 1) 的弹簧版。 */
    const val MorphDamping = 0.6f
    const val MorphStiffness = 400f

    /** 状态强调（水平仪调平时中心环放大）：明显回弹。 */
    const val EmphasisDamping = 0.45f
    const val EmphasisStiffness = 400f

    /** 说明卡升起：带一点回弹地停住。 */
    const val SheetDamping = 0.75f
    const val SheetStiffness = 420f

    /** 说明卡收起、拖下去后关闭或弹回：不回弹，快一些。 */
    const val SheetSettleDamping = 1f
    const val SheetSettleStiffness = 600f

    /** 版面尺寸变化（一块内容展开、收起，把别的内容顶开）：不回弹。整块内容跟着尺寸来回晃很难看，所以不带过冲。 */
    const val LayoutDamping = 1f
    const val LayoutStiffness = 500f
}

/** 时长，单位毫秒。只剩颜色和读数用补间；控件的位移、缩放、形状见 [ToolboxSprings]。 */
object ToolboxDurations {
    /** 控件颜色过渡：分段切换、按钮变色。短，手指一离开颜色就到位。 */
    const val ControlColor = 150

    /** 整块颜色的状态反馈，例如水平仪调平后仪表区反色。 */
    const val StateChange = 250

    /** 说明卡收起时的淡出。 */
    const val SheetFade = 150

    /** 读数跟随：气泡、表盘。 */
    const val ReadingFollow = 90

    /** 读数过渡：频谱柱、电平条、刻度条游标。 */
    const val ReadingSettle = 130

    /** 同一位置换内容：旧内容淡出。 */
    const val ContentFadeOut = 90

    /** 同一位置换内容：新内容淡入，等旧内容淡出后开始。 */
    const val ContentFadeIn = 180

    /** 等着的读数到了：直接淡入，不等别的。只是免得硬跳出来，短到不觉得慢。 */
    const val ReadingIn = 100

    /** 列表项、插进版面的一块内容出现和消失时的淡入淡出。 */
    const val ItemFade = 150

    /** 仪表刚有读数：表盘从停着的角度转到实际角度。 */
    const val DialTurn = 500

    /** 定位成功：地球从现在的朝向转到所在的位置。 */
    const val GlobeTurn = 1_100

    /** 同一批东西换一种看法（天空图 ↔ 地球）：每一颗都要让人跟得上。 */
    const val ViewMorph = 700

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
    /** 控件：选中块滑动、标签切换等位移 / 缩放，弹簧，轻微回弹。 */
    fun <T> control(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(ToolboxSprings.ControlDamping, ToolboxSprings.ControlStiffness, visibilityThreshold)

    /** 控件：主操作按钮的形状变化，弹簧，回弹明显一些。 */
    fun <T> morph(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(ToolboxSprings.MorphDamping, ToolboxSprings.MorphStiffness, visibilityThreshold)

    /** 按下缩放：硬弹簧、不回弹（[dev.toolbox.ui.components.PressScaleIndication]）。 */
    fun <T> pressDown(): FiniteAnimationSpec<T> = spring(ToolboxSprings.PressDamping, ToolboxSprings.PressStiffness)

    /** 松开恢复：软一点的弹簧，带一点回弹。 */
    fun <T> pressRelease(): FiniteAnimationSpec<T> = spring(ToolboxSprings.ReleaseDamping, ToolboxSprings.ReleaseStiffness)

    /** 控件：颜色过渡（分段选中、按钮变色），不回弹（颜色回弹没有意义），150 ms。 */
    fun <T> controlColor(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ControlColor, ToolboxEasing.Ease)

    /** 状态反馈：整块换色，250 ms。 */
    fun <T> stateChange(): FiniteAnimationSpec<T> = spec(ToolboxDurations.StateChange, ToolboxEasing.Ease)

    /** 状态反馈：带强回弹的放大，例如水平仪调平时中心环放大。 */
    fun <T> stateEmphasis(): FiniteAnimationSpec<T> =
        spring(ToolboxSprings.EmphasisDamping, ToolboxSprings.EmphasisStiffness)

    /** 说明卡拖下去后松手：关闭时滑出去、不够远时弹回原位。不回弹。 */
    fun <T> sheetSettle(): FiniteAnimationSpec<T> =
        spring(ToolboxSprings.SheetSettleDamping, ToolboxSprings.SheetSettleStiffness)

    /** 贴屏取色时摄像头周围的一圈放大、缩小、换颜色。 */
    fun <T> lampSpot(): FiniteAnimationSpec<T> = spec(ToolboxDurations.LampSpot, ToolboxEasing.EaseOut)

    /** 测出的颜色涌出、铺满整屏：开头快，越来越慢。 */
    fun <T> colorPour(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ColorPour, ToolboxEasing.EaseOut)

    /** 整块面板换状态色时从中心铺开、收回。 */
    fun <T> statePour(): FiniteAnimationSpec<T> = spec(ToolboxDurations.StatePour, ToolboxEasing.EaseOut)

    /** 铺满的颜色收成一张色卡。 */
    fun <T> colorFold(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ColorFold, ToolboxEasing.EaseInOut)

    /**
     * 读数：匀速跟随，90 ms。传感器驱动的气泡、表盘、游标不用它：它们拿的是平滑后的轨迹，按帧求值
     * （[rememberTrajectoryValue]），再加一层过渡只会让指针落后于手。留给不经过平滑、偶尔跳一下的值。
     */
    fun <T> readingFollow(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ReadingFollow, ToolboxEasing.Linear)

    /** 读数：短过渡，130 ms，不回弹。用于频谱柱高度、电平条、刻度条游标。 */
    fun <T> readingSettle(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ReadingSettle, ToolboxEasing.EaseOut)

    /** 读数从有到没有、从一种内容换成另一种：旧的先淡出。平时数字跳动不用它，否则读数会慢半拍。 */
    fun <T> valueOut(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ContentFadeOut, ToolboxEasing.Ease)

    /** 和 [valueOut] 成对：新的再淡入。 */
    fun <T> valueIn(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ContentFadeIn, ToolboxEasing.EaseOut)

    /** 等着的读数到了（原来是空白或「—」）：立刻淡入，前面没有 [valueOut]。 */
    fun <T> readingIn(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ReadingIn, ToolboxEasing.EaseOut)

    /** 演示一个计算过程：匀速走完 [durationMillis]，每一步自己在里面安排快慢。 */
    fun <T> walkthrough(durationMillis: Int): FiniteAnimationSpec<T> = spec(durationMillis, ToolboxEasing.Linear)

    /** 仪表刚有读数时，表盘转到实际角度：开头快，越来越慢，不回弹。之后直接跟着读数走，不再用它。 */
    fun <T> dialTurn(): FiniteAnimationSpec<T> = spec(ToolboxDurations.DialTurn, ToolboxEasing.EaseOut)

    /** 地球转到所在的位置：慢慢起步、慢慢停下。 */
    fun <T> globeTurn(): FiniteAnimationSpec<T> = spec(ToolboxDurations.GlobeTurn, ToolboxEasing.EaseInOut)

    /** 同一批东西换一种看法时，从旧位置移到新位置。 */
    fun <T> viewMorph(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ViewMorph, ToolboxEasing.EaseInOut)

    /** 底部卡片升起：上移 40 dp 并淡入，弹簧，带一点回弹。 */
    @Composable
    fun sheetEnter(): EnterTransition {
        if (reduced) return EnterTransition.None
        val offset = with(LocalDensity.current) { 40.dp.roundToPx() }
        return slideInVertically(
            spring(ToolboxSprings.SheetDamping, ToolboxSprings.SheetStiffness, IntOffset.VisibilityThreshold),
        ) { offset } + fadeIn(tween(ToolboxDurations.SheetFade, easing = ToolboxEasing.Ease))
    }

    /** 底部卡片收起：下移并淡出，不回弹。拖下去关闭时接着拖到的位置继续往下走。 */
    @Composable
    fun sheetExit(): ExitTransition {
        if (reduced) return ExitTransition.None
        val offset = with(LocalDensity.current) { 40.dp.roundToPx() }
        return slideOutVertically(sheetSettle()) { offset } +
            fadeOut(tween(ToolboxDurations.SheetFade, easing = ToolboxEasing.Ease))
    }

    // ── 版面变化：内容出现、消失、换一种状态、列表项增删 ──

    /** 版面尺寸变化（展开、收起、被顶开）：弹簧，不回弹。给 `animateContentSize` 和下面几个过渡用。 */
    fun <T> layoutChange(visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        spring(ToolboxSprings.LayoutDamping, ToolboxSprings.LayoutStiffness, visibilityThreshold)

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
     * 同一个位置换内容（加载中 → 列表、权限提示 → 读数区、一种模式 → 另一种）：旧的先淡出，新的再淡入，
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
                tween(ToolboxDurations.ContentFadeIn, delayMillis = ToolboxDurations.ContentFadeOut, easing = ToolboxEasing.EaseOut),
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
     * 容器尺寸用 [layoutChange] 过渡、过渡中按当前尺寸裁切。[contentSwap] 是先淡出再淡入，两块同色的大色块之间会闪一下页面底色，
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

    /** 列表项补位（别的项增删、重排后滑到新位置）：弹簧，轻微回弹。 */
    fun itemPlacement(): FiniteAnimationSpec<IntOffset> = control(IntOffset.VisibilityThreshold)

    /** 列表项出现、消失的淡入淡出。 */
    fun itemFade(): FiniteAnimationSpec<Float> = spec(ToolboxDurations.ItemFade, ToolboxEasing.Ease)

    /**
     * 不是 Lazy 布局的一组东西重排、变大小时滑到新位置（`LookaheadScope` + `Modifier.animateBounds` 的 boundsTransform）：
     * 和列表项补位同一个弹簧。
     */
    fun boundsChange(): BoundsTransform = BoundsTransform { _, _ -> control(Rect.VisibilityThreshold) }

    /** 整页内容淡入，例如压暗模式出现。 */
    fun fadeEnter(durationMillis: Int = 300): EnterTransition =
        if (reduced) EnterTransition.None else fadeIn(tween(durationMillis, easing = ToolboxEasing.EaseOut))

    /** 整页内容淡出。 */
    fun fadeExit(durationMillis: Int = 200): ExitTransition =
        if (reduced) ExitTransition.None else fadeOut(tween(durationMillis, easing = ToolboxEasing.EaseOut))

    private fun <T> spec(durationMillis: Int, easing: Easing): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(durationMillis, easing = easing)

    private fun <T> spring(dampingRatio: Float, stiffness: Float, visibilityThreshold: T? = null): FiniteAnimationSpec<T> =
        if (reduced) snap() else androidx.compose.animation.core.spring(dampingRatio, stiffness, visibilityThreshold)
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
 * 同 [rememberLoopProgress]，给一个小点明暗这类一帧只差一点点的循环用。页面上有曲线在滚时和它同一拍，不为小点多画一帧；
 * 别的都没动时一秒约 [COARSE_LOOP_HZ] 次，不用为一个小点让整个屏幕每秒画 60 次。
 */
@Composable
fun rememberCoarseLoopProgress(periodMillis: Int): State<Float>? {
    if (ToolboxTheme.motion.reduced) return null
    val progress = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(periodMillis) {
        val start = withInfiniteAnimationFrameNanos { it }
        val alone = minFrameIntervalNanos(COARSE_LOOP_HZ)
        var frame = NO_FRAME
        while (true) {
            frame = DisplayFrameClock.follow(frame, if (DisplayFrameClock.isDriven()) MIN_FRAME_INTERVAL_NANOS else alone)
            progress.floatValue = ((frame - start).coerceAtLeast(0L) / 1_000_000L % periodMillis) / periodMillis.toFloat()
        }
    }
    return progress
}

private const val COARSE_LOOP_HZ = 30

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
        snapshotFlow { latest() }.collectLatest { current ->
            if (current == null) {
                value.value = null
                return@collectLatest
            }
            if (reduced) {
                value.value = current.at(System.nanoTime())
                return@collectLatest
            }
            while (true) {
                // 帧时间和 System.nanoTime() 同一个基准（Choreographer），和读数的到达时间对得上
                val t = withFrameNanos { it }
                value.value = current.at(t)
                if (current.isSettled(t)) break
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
