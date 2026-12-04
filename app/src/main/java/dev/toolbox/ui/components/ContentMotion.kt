package dev.toolbox.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * 页面里「一块内容换成另一块」「多出一块、少掉一块」的过渡，工具页共用。规格都来自 ToolboxMotion，
 * 「减少动态效果」时直接换、直接出现和消失。列表里的行见 ListMotion.kt。
 */

/**
 * 同一个位置换一种内容（权限提示、说明、读数区）：新的盖在旧的上面淡入，尺寸平滑过渡（[ToolboxMotion.swapOver]）。
 * 只在 [key] 变了时过渡，读数、计时文字的变化不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 *
 * @param key 内容的种类。按「状态的种类」取，不要让每秒变一次的值进来。
 * @param label 给动画检查工具看的名字。
 */
@Composable
fun <S> PanelSwap(
    target: S,
    key: (S) -> Any?,
    modifier: Modifier = Modifier,
    label: String = "panel-swap",
    content: @Composable (S) -> Unit,
) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        modifier = modifier,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = label,
    ) { shown ->
        Box(Modifier.leavingHidden(this)) { content(shown) }
    }
}

/**
 * [above] 下面跟一块可有可无的内容（[value] 为 null 时没有）：出现、消失时连同上面的间距 [gap] 一起展开、收起，
 * 外层列的固定间距不会在动画开始或结束时跳一下。收起的过程中画的是最后一次的值。
 */
@Composable
fun <T : Any> FollowedBy(value: T?, gap: Dp, above: @Composable () -> Unit, below: @Composable (T) -> Unit) {
    val motion = ToolboxTheme.motion
    val shown = rememberLastNonNull(value)
    Column(Modifier.fillMaxWidth()) {
        above()
        AnimatedVisibility(visible = value != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            if (shown != null) {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(gap))
                    below(shown)
                }
            }
        }
    }
}

/**
 * 插在上一块下面的一块（提示条、临时说明）：出现时展开高度并淡入，把下面的内容平滑地顶开，消失时反过来。
 * 和上一块放在同一个 Column 里，块间距 [gap] 也一起展开（放在外层的 spacedBy 里会在第一帧就跳出一个间距）。
 * 内容要自己记住收起过程中该画什么（值已经没了的话用 [rememberLastNonNull]），或者直接用 [FollowedBy]。
 */
@Composable
fun ExpandingBelow(visible: Boolean, gap: Dp = ToolboxDimens.SectionGap, content: @Composable () -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible = visible, enter = motion.expandEnter(), exit = motion.collapseExit()) {
        Box(Modifier.padding(top = gap)) { content() }
    }
}
