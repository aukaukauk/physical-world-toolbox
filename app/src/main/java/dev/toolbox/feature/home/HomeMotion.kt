package dev.toolbox.feature.home

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics

/** 首页切换页签时的几条判断（纯函数，有单元测试）。 */
internal object HomeTabMotion {
    /**
     * 标题和分段切换要不要原地不动（不跟着正文淡出淡入）。[tabs] 是这次过渡涉及的页签（切换前、切换后、这一份内容的），
     * 它们都显示分段、列表都停在最顶上时，新旧两份标题和分段完全叠在一起，原地不动看不出换过；
     * 否则（换到没有分段的「记录」、某个列表滚下去了）让它们跟正文一起换，不在新内容上留一个旧标题。
     */
    fun headerStill(tabs: Collection<HomeTab>, atTop: (HomeTab) -> Boolean): Boolean =
        tabs.all { it.showsSegment && atTop(it) }

    /**
     * 新建的列表里分段切换先停在哪一格：切换前的页签有分段时停在它那一格（下一帧再换到 [shown]，选中状态从旧的一格过渡过去），
     * 否则（从「记录」切过来、第一次显示）直接是 [shown] 那一格。
     */
    fun initialSegment(from: HomeTab, shown: HomeTab): Int =
        HomeTab.segments.indexOf(from).takeIf { it >= 0 } ?: HomeTab.segments.indexOf(shown).coerceAtLeast(0)
}

/**
 * 过渡中正在离开的那一份内容：读屏不再念它（新旧两份同时在场时只念新的）。
 * 只在进出状态变的时候重组一次。
 */
@Composable
internal fun Modifier.leavingHidden(scope: AnimatedVisibilityScope): Modifier =
    if (scope.transition.targetState == EnterExitState.PostExit) clearAndSetSemantics { } else this
