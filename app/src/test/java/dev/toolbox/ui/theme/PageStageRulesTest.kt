package dev.toolbox.ui.theme

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterExitState.PostExit
import androidx.compose.animation.EnterExitState.PreEnter
import androidx.compose.animation.EnterExitState.Visible
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「页面展开完了没有」的判定：重活等它开始，所以它不能早到（转场中间），也不能卡在 false。 */
class PageStageRulesTest {

    // ── 第一次组合时的初值 ──

    @Test
    fun `a page shown without a transition is settled on its first frame`() {
        // 冷启动的第一页、进程恢复、配置变化后重建：AnimatedContent 直接给 Visible → Visible
        assertTrue(PageStageRules.settled(reduced = false, current = Visible, target = Visible))
    }

    @Test
    fun `a page that is still opening is not settled`() {
        assertFalse(PageStageRules.settled(reduced = false, current = PreEnter, target = Visible))
    }

    @Test
    fun `reduced motion is always settled`() {
        assertTrue(PageStageRules.settled(reduced = true, current = PreEnter, target = Visible))
        assertTrue(PageStageRules.settled(reduced = true, current = Visible, target = PostExit))
    }

    // ── 打开 ──

    @Test
    fun `settles when the enter transition finishes`() {
        val timeline = run(
            Obs(PreEnter, Visible),
            Obs(PreEnter, Visible),
            Obs(Visible, Visible),
        )
        assertEquals(listOf(false, false, true), timeline.map { it.first })
        assertTrue(timeline.none { it.second })
    }

    @Test
    fun `settles when the entry is resumed even if the transition state lags`() {
        // 导航图在全部转场结束后才把条目推到 RESUMED：两个信号谁先到都算
        val timeline = run(Obs(PreEnter, Visible), Obs(PreEnter, Visible, resumed = true))
        assertEquals(listOf(false, true), timeline.map { it.first })
    }

    @Test
    fun `a stuck transition settles after the timeout instead of staying false`() {
        val timeline = run(Obs(PreEnter, Visible), Obs(PreEnter, Visible, timedOut = true))
        assertEquals(listOf(false, true), timeline.map { it.first })
    }

    @Test
    fun `the timeout is long enough for the container transform`() {
        // 容器变换的弹簧约 0.5 秒落位；超时要比它长，不能在转场中间开始干活
        assertTrue(PageStageRules.SETTLE_TIMEOUT_MILLIS >= 1_000L)
    }

    // ── 离开 ──

    @Test
    fun `leaving does not unsettle a settled page`() {
        val timeline = run(
            Obs(Visible, Visible),
            Obs(Visible, PostExit),
            Obs(PostExit, PostExit),
        )
        assertEquals(listOf(true, true, true), timeline.map { it.first })
        assertEquals(listOf(false, true, true), timeline.map { it.second })
    }

    @Test
    fun `backing out while still opening never settles`() {
        // 打开途中按返回：不再开始干活（例如不在收起途中绑定相机），直到页面离开组合
        val timeline = run(
            Obs(PreEnter, Visible),
            Obs(PreEnter, PostExit),
            Obs(PreEnter, PostExit, resumed = false, timedOut = true),
            Obs(PostExit, PostExit),
        )
        assertTrue(timeline.none { it.first })
        assertEquals(listOf(false, true, true, true), timeline.map { it.second })
    }

    @Test
    fun `an interrupted exit stops leaving`() {
        val timeline = run(Obs(Visible, Visible), Obs(Visible, PostExit), Obs(Visible, Visible))
        assertEquals(listOf(false, true, false), timeline.map { it.second })
        assertTrue(timeline.all { it.first })
    }

    @Test
    fun `leaving follows the target state only`() {
        assertTrue(PageStageRules.leaving(PostExit))
        assertFalse(PageStageRules.leaving(Visible))
        assertFalse(PageStageRules.leaving(PreEnter))
    }

    private data class Obs(
        val current: EnterExitState,
        val target: EnterExitState,
        val resumed: Boolean = false,
        val timedOut: Boolean = false,
        val reduced: Boolean = false,
    )

    /** 按 rememberPageStage 的做法跑一串观察：初值取第一条，之后每条都经过 [PageStageRules.next]。 */
    private fun run(vararg observations: Obs): List<Pair<Boolean, Boolean>> {
        val first = observations.first()
        var settled = PageStageRules.settled(first.reduced, first.current, first.target)
        return observations.map { o ->
            val (s, l) = PageStageRules.next(settled, o.reduced, o.current, o.target, o.resumed, o.timedOut)
            settled = s
            s to l
        }
    }
}
