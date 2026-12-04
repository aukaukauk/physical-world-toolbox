package dev.toolbox.feature.blescan

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateBounds
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LookaheadScope
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled

/*
 * 不是 Lazy 的列表（整页是 ToolScaffold 的滚动列）里一行的增删、补位动效。
 * 蓝牙扫描、GATT、Wi-Fi、蜂窝、USB、传感器清单几页共用；规格都来自 ToolboxMotion，「减少动态效果」时什么也不做。
 * 以后可以收进 ui/theme/Motion.kt。
 */

/**
 * 这一刻能不能做行的补位动画：页面展开完、没在离开、没有「减少动态效果」。
 * 页面打开、关闭的转场期间不让行追着版面跑（转场时整页在缩放，那时的版面变化不该有动画）。
 */
@Composable
internal fun rememberRowMotion(): Boolean {
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()
    return settled && !leaving && !ToolboxTheme.motion.reduced
}

/**
 * 行的补位：只做「同样大小、换了位置」的滑动（[ToolboxMotion.boundsChange] 的弹簧）。
 * 大小变了（展开参数、换行、里面有一块在展开）时直接到位，让里面自己的展开动画来管高度，不和它抢。
 */
internal fun rowBounds(motion: ToolboxMotion): BoundsTransform = BoundsTransform { initial, target ->
    if (initial.size == target.size) motion.control(Rect.VisibilityThreshold) else snap()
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
internal fun MotionRow(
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
        val alpha = remember { Animatable(0f) }
        LaunchedEffect(alpha) { alpha.animateTo(1f, motion.itemFade()) }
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
internal fun <T : Any> rememberLastNonNull(value: T?): T? {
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
 */
@Composable
internal fun AnimatedVisibilityScope.SwapPane(spacing: Dp, content: @Composable ColumnScope.() -> Unit) {
    val exiting = transition.targetState == EnterExitState.PostExit
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (exiting) Modifier.clearAndSetSemantics {} else Modifier),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}
