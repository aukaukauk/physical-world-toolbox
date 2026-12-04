package dev.toolbox.ui.theme

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import dev.toolbox.core.measure.Trajectory
import kotlinx.coroutines.flow.collectLatest

/*
 * 动效分三类（PRD「设计语言 · 动效」）：
 *
 * - 控件：按钮按下、标签切换、说明卡弹出、录制按钮变形。带回弹，250–350 ms。
 * - 读数：数字、频谱、电平条、水平仪气泡。不回弹，90–130 ms，如实跟随数据。
 * - 环境：首页分类色块上的小图形。持续循环的慢动画。
 *
 * 系统关闭动画（开发者选项或无障碍里的「移除动画」，表现为 animator duration scale = 0）时，
 * 全部动画和过渡都关掉。唯一的判断来源是 [ToolboxMotion.reduced]，由 ToolboxTheme 统一提供。
 * 用这里的 spec 和 [rememberLoopProgress] 写动画，就自动遵守这条规则。
 */

/** 缓动曲线，数值和原型的 CSS 一致。 */
object ToolboxEasing {
    /** 控件回弹：`cubic-bezier(.34, 1.56, .64, 1)`。 */
    val Overshoot: Easing = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)

    /** 说明卡升起，回弹稍弱：`cubic-bezier(.34, 1.4, .64, 1)`。 */
    val OvershootSoft: Easing = CubicBezierEasing(0.34f, 1.4f, 0.64f, 1f)

    /** 状态反馈的强回弹，例如水平仪调平时中心环放大：`cubic-bezier(.34, 1.8, .64, 1)`。 */
    val OvershootStrong: Easing = CubicBezierEasing(0.34f, 1.8f, 0.64f, 1f)

    /** CSS `ease`，原型里颜色过渡的默认曲线。 */
    val Ease: Easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

    /** CSS `ease-in-out`，环境动画用。 */
    val EaseInOut: Easing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

    /** CSS `ease-out`，读数柱子的高度过渡用。 */
    val EaseOut: Easing = CubicBezierEasing(0f, 0f, 0.58f, 1f)

    /** 匀速，读数跟随（气泡位置、表盘角度）用。 */
    val Linear: Easing = LinearEasing
}

/** 时长，单位毫秒。 */
object ToolboxDurations {
    /** 按下缩放和回弹。 */
    const val Press = 280

    /** 主操作按钮变形（圆角 30 → 20）。 */
    const val Morph = 350

    /** 控件颜色过渡：分段切换、按钮变色。 */
    const val ControlColor = 250

    /** 说明卡升起。 */
    const val Sheet = 350

    /** 整块颜色的状态反馈，例如水平仪调平后仪表区反色。 */
    const val StateChange = 350

    /** 读数跟随：气泡、表盘。 */
    const val ReadingFollow = 90

    /** 读数过渡：频谱柱、电平条、刻度条游标。 */
    const val ReadingSettle = 130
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
    /** 控件：按下缩放、标签切换等位移 / 缩放，带回弹，280 ms。 */
    fun <T> control(): FiniteAnimationSpec<T> = spec(ToolboxDurations.Press, ToolboxEasing.Overshoot)

    /** 控件：主操作按钮的形状变化，带回弹，350 ms。 */
    fun <T> morph(): FiniteAnimationSpec<T> = spec(ToolboxDurations.Morph, ToolboxEasing.Overshoot)

    /** 控件：颜色过渡（分段选中、按钮变色），不回弹（颜色回弹没有意义），250 ms。 */
    fun <T> controlColor(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ControlColor, ToolboxEasing.Ease)

    /** 状态反馈：整块换色，350 ms。 */
    fun <T> stateChange(): FiniteAnimationSpec<T> = spec(ToolboxDurations.StateChange, ToolboxEasing.Ease)

    /** 状态反馈：带强回弹的放大，例如水平仪调平时中心环放大，400 ms。 */
    fun <T> stateEmphasis(): FiniteAnimationSpec<T> = spec(400, ToolboxEasing.OvershootStrong)

    /**
     * 读数：匀速跟随，90 ms。传感器驱动的气泡、表盘、游标不用它：它们拿的是平滑后的轨迹，按帧求值
     * （[rememberTrajectoryValue]），再加一层过渡只会让指针落后于手。留给不经过平滑、偶尔跳一下的值。
     */
    fun <T> readingFollow(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ReadingFollow, ToolboxEasing.Linear)

    /** 读数：短过渡，130 ms，不回弹。用于频谱柱高度、电平条、刻度条游标。 */
    fun <T> readingSettle(): FiniteAnimationSpec<T> = spec(ToolboxDurations.ReadingSettle, ToolboxEasing.EaseOut)

    /** 底部卡片升起：上移 40 dp 并淡入，带回弹。 */
    @Composable
    fun sheetEnter(): EnterTransition {
        if (reduced) return EnterTransition.None
        val offset = with(LocalDensity.current) { 40.dp.roundToPx() }
        return slideInVertically(tween(ToolboxDurations.Sheet, easing = ToolboxEasing.OvershootSoft)) { offset } +
            fadeIn(tween(ToolboxDurations.Sheet, easing = ToolboxEasing.Ease))
    }

    /** 底部卡片收起：下移并淡出，不回弹，比升起快。 */
    @Composable
    fun sheetExit(): ExitTransition {
        if (reduced) return ExitTransition.None
        val offset = with(LocalDensity.current) { 40.dp.roundToPx() }
        return slideOutVertically(tween(200, easing = ToolboxEasing.Ease)) { offset } +
            fadeOut(tween(200, easing = ToolboxEasing.Ease))
    }

    /** 整页内容淡入，例如压暗模式出现。 */
    fun fadeEnter(durationMillis: Int = 300): EnterTransition =
        if (reduced) EnterTransition.None else fadeIn(tween(durationMillis, easing = ToolboxEasing.EaseOut))

    /** 整页内容淡出。 */
    fun fadeExit(durationMillis: Int = 200): ExitTransition =
        if (reduced) ExitTransition.None else fadeOut(tween(durationMillis, easing = ToolboxEasing.EaseOut))

    private fun <T> spec(durationMillis: Int, easing: Easing): FiniteAnimationSpec<T> =
        if (reduced) snap() else tween(durationMillis, easing = easing)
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
