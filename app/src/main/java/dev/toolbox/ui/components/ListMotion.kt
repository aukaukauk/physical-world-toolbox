package dev.toolbox.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateBounds
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/*
 * 列表里一项的增删、补位动效。规格都来自 ToolboxMotion，「减少动态效果」时什么也不做。
 * - LazyColumn 的项：motionItem、motionSwapItem（首页、搜索、记录）。
 * - 不是 Lazy 的列表（整页是 ToolScaffold 的滚动列）里的行：MotionRow（蓝牙扫描、Wi-Fi、蜂窝、USB、传感器清单）。
 * - AnimatedContent / AnimatedVisibility 里正在离开的那一份内容：leavingHidden、SwapPane、rememberLastNonNull。
 */

/**
 * LazyColumn 里一项的增删和补位：出现、消失时淡入淡出（[ToolboxMotion.itemFade]），别的项增删后用弹簧滑到新位置
 * （[ToolboxMotion.itemPlacement]）。放在项最外层 modifier 的最前面，项要有稳定的 key。
 * [scope] 传 `item { }` / `items { }` 里的 `this`，[motion] 传 `ToolboxTheme.motion`。
 *
 * 内容每秒都在重排的列表（按信号强度排序的扫描结果）不要用：整屏会一直在动。先让顺序稳定下来。
 */
fun Modifier.motionItem(scope: LazyItemScope, motion: ToolboxMotion): Modifier {
    if (motion.reduced) return this
    return with(scope) {
        this@motionItem.animateItem(
            fadeInSpec = motion.itemFade(),
            placementSpec = motion.itemPlacement(),
            fadeOutSpec = motion.itemFade(),
        )
    }
}

/**
 * 同 [motionItem]，但淡入淡出错开，和 [ToolboxMotion.contentSwap] 一个节奏：去掉的先用 90 ms 淡出，
 * 新出现的等它淡完再用 180 ms 淡入。
 *
 * 用在「一块换成另一块」的列表上：空状态换成第一条记录、加载中换成列表、打字时搜索结果连着变。
 * 这时旧的和新的在同一个位置，同时淡入淡出会叠在一起；错开以后旧的先走、新的后到。
 * 新的一项出现在最上面时，下面的先让开，它再淡进来。
 */
fun Modifier.motionSwapItem(scope: LazyItemScope, motion: ToolboxMotion): Modifier {
    if (motion.reduced) return this
    return with(scope) {
        this@motionSwapItem.animateItem(
            fadeInSpec = tween(
                ToolboxDurations.ContentFadeIn,
                delayMillis = ToolboxDurations.ContentFadeOut,
                easing = ToolboxEasing.EaseOut,
            ),
            placementSpec = motion.itemPlacement(),
            fadeOutSpec = tween(ToolboxDurations.ContentFadeOut, easing = ToolboxEasing.Ease),
        )
    }
}

/**
 * 过渡中正在离开的那一份内容：读屏不再念它（新旧两份同时在场时只念新的）。
 * [scope] 传 `AnimatedContent` / `AnimatedVisibility` 内容里的 `this`。只在进出状态变的时候重组一次。
 */
fun Modifier.leavingHidden(scope: AnimatedVisibilityScope): Modifier =
    if (scope.transition.targetState == EnterExitState.PostExit) clearAndSetSemantics { } else this

/**
 * 这一刻能不能做行的补位动画：页面展开完、没在离开、没有「减少动态效果」。
 * 页面打开、关闭的转场期间不让行追着版面跑（转场时整页在缩放，那时的版面变化不该有动画）。
 */
@Composable
fun rememberRowMotion(): Boolean {
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()
    return settled && !leaving && !ToolboxTheme.motion.reduced
}

/**
 * 行的补位：只做「同样大小、换了位置」的滑动（[ToolboxMotion.boundsChange] 的弹簧）。
 * 大小变了（展开参数、换行、里面有一块在展开）时直接到位，让里面自己的展开动画来管高度，不和它抢。
 */
fun rowBounds(motion: ToolboxMotion): BoundsTransform = BoundsTransform { initial, target ->
    if (initial.size == target.size) motion.layoutChange(Rect.VisibilityThreshold) else snap()
}

/**
 * 每批只从零淡入一次，无需每帧再跟踪速度、互斥和目标变化。
 * 插值及结束条件仍由 Compose 的同一份规格决定，倍率与 animate 一样在每次等帧前读。
 */
internal suspend fun runRowFade(spec: FiniteAnimationSpec<Float>, draw: (Float) -> Unit) {
    val fade = TargetBasedAnimation(spec, Float.VectorConverter, 0f, 1f)
    val scale = coroutineContext[MotionDurationScale]
    var start = Long.MIN_VALUE
    do {
        val factor = scale?.scaleFactor ?: 1f
        val done = withFrameNanos { now ->
            if (start == Long.MIN_VALUE) start = now
            val elapsed = if (factor == 0f) fade.durationNanos else ((now - start) / factor).toLong()
            draw(fade.getValueFromNanos(elapsed))
            fade.isFinishedFromNanos(elapsed)
        }
    } while (!done)
}

/**
 * 同一列表同时进场的行共用一次淡入。每个 key 第一次组合时加入这一批，下一次提交时开新批。
 * 后插入的行从零开始，留下的行沿用原进度。最后一行离场就取消这一批，不更改补位或点按的动画。
 */
@Stable
internal class RowFades(private val scope: CoroutineScope) {
    private var pending: Batch? = null

    // 每行在自己的位置 remember 同一批。Compose 会在每处进入或移除时各通知一次。
    private inner class Batch(private val motion: ToolboxMotion) : RememberObserver {
        val alpha = mutableFloatStateOf(0f)
        private var rows = 0
        private var job: Job? = null

        override fun onRemembered() {
            if (rows++ != 0) return
            if (pending === this) pending = null
            job = scope.launch {
                runRowFade(motion.itemFade()) { alpha.floatValue = it }
            }
        }

        override fun onForgotten() {
            if (--rows == 0) job?.cancel()
        }

        override fun onAbandoned() {
            if (pending === this) pending = null
        }
    }

    @Composable
    fun entrance(motion: ToolboxMotion): State<Float> =
        remember(this) { pending ?: Batch(motion).also { pending = it } }.alpha
}

@Composable
internal fun rememberRowFades(): RowFades {
    val scope = rememberCoroutineScope()
    return remember(scope) { RowFades(scope) }
}

/**
 * 列表里的一行，放在 `key(…)` 里面，作为这一行最外层：
 * - [appear]：第一次出现时淡入（[ToolboxMotion.itemFade]，只改透明度，不动版面）。认不出是哪一项的行（按序号的键）传 false。
 * - [lookahead]：不为 null 时，别的行增删、换顺序后这一行滑到新位置（[rowBounds]）。传同一个 [LookaheadScope]，
 *   它要包住这些行的共同父布局；转场期间、减少动态效果时传 null（见 [rememberRowMotion]）。
 *
 * 消失不做动画：行直接移走，下面的行滑上来补位。每秒都在增删的扫描结果这样最轻，也不会留着已经不在的设备。
 */
@Composable
internal fun RowFades.MotionRow(
    lookahead: LookaheadScope?,
    modifier: Modifier = Modifier,
    appear: Boolean = true,
    content: @Composable () -> Unit,
) {
    val motion = ToolboxTheme.motion
    var m = modifier
    if (lookahead != null && !motion.reduced) {
        m = m.animateBounds(lookahead, boundsTransform = rowBounds(motion))
    }
    if (appear && !motion.reduced) {
        val alpha = entrance(motion)
        // 透明度在绘制阶段读：淡入的每一帧只重画这一行
        m = m.graphicsLayer { this.alpha = alpha.value }
    }
    Box(m) { content() }
}

/**
 * 最近一次不为 null 的 [value]。`AnimatedContent` / `AnimatedVisibility` 退出的过渡期间状态已经变成 null，
 * 退出的那一份还要接着画原来的内容。只在组合里记一个普通字段，不是快照状态，不会引起额外的重组。
 */
@Composable
fun <T : Any> rememberLastNonNull(value: T?): T? {
    val last = remember { LastValue<T>() }
    if (value != null) last.value = value
    return last.value
}

private class LastValue<T : Any> {
    var value: T? = null
}

/**
 * `AnimatedContent` 里一种状态的内容：一列块（块间距 [spacing]，和页面正文一样）。
 * 正在退出的那一份对读屏隐藏，过渡期间读屏不会把旧内容和新内容都念一遍。
 * [ToolScaffold] 换了一层（depth）时滚动位置跟着换，退出的这一份补上两层的差，淡出时停在原地不跳。
 */
@Composable
fun AnimatedVisibilityScope.SwapPane(spacing: Dp, content: @Composable ColumnScope.() -> Unit) {
    val scroll = LocalPageScroll.current
    // 自己在场时用的是哪一层的滚动位置；只记一个普通字段，离场后不再更新
    val own = remember { LastValue<ScrollState>() }
    if (transition.targetState != EnterExitState.PostExit) own.value = scroll
    val left = own.value
    val hold = if (scroll != null && left != null && left !== scroll) {
        Modifier.graphicsLayer { translationY = (scroll.value - left.value).toFloat() }
    } else {
        Modifier
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(hold)
            .leavingHidden(this),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}
