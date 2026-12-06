package dev.toolbox.feature.hearing

import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HearingUiStateTest {

    /** 一个能听到 [limitHz] 及以下的人把这只耳朵答完。 */
    private fun HearingSession.answerUntilNextEar(limitHz: Int): HearingSession {
        var s = this
        val ear = s.ear
        while (s.testing && s.ear == ear) s = s.answer(s.probeHz!! <= limitHz)
        return s
    }

    private fun limit(low: Int, ceiling: Boolean = false) = HearingOutcome.Limit(low, low + 500, ceiling)

    private fun done(
        left: HearingOutcome? = null,
        right: HearingOutcome? = null,
        both: HearingOutcome? = null,
    ) = HearingSession(
        phase = HearingPhase.DONE,
        plan = if (both != null) HearingPlan.BOTH else HearingPlan.SEPARATE,
        left = left,
        right = right,
        both = both,
    )

    // ── 测法、音量、按钮 ──

    @Test
    fun `separate ears are disabled on the speaker and shown as both`() {
        val s = HearingUiState(plan = HearingPlan.SEPARATE, route = OutputRoute.SPEAKER)
        assertEquals(setOf(HearingPlan.SEPARATE.ordinal), s.disabledPlans)
        assertEquals(HearingPlan.BOTH, s.shownPlan)
        val wired = s.copy(route = OutputRoute.WIRED)
        assertTrue(wired.disabledPlans.isEmpty())
        assertEquals(HearingPlan.SEPARATE, wired.shownPlan)
    }

    @Test
    fun `nothing can be changed while testing`() {
        val s = HearingUiState(
            session = HearingSession().start(HearingPlan.SEPARATE, OutputRoute.WIRED),
            route = OutputRoute.WIRED,
            outputActive = true,
        )
        assertEquals(setOf(0, 1), s.disabledPlans)
        assertFalse(s.canLevelDown)
        assertFalse(s.canLevelUp)
        assertEquals(HearingPrimary.HEARD, s.primary)
        assertEquals(HearingSecondary.NOT_HEARD, s.secondary)
        assertEquals("8.0", s.heroValue)
    }

    @Test
    fun `level steps stay between minus 36 and minus 12 dB`() {
        assertEquals(-21, HearingUiState.stepLevel(-24, up = true))
        assertEquals(-12, HearingUiState.stepLevel(-12, up = true))
        assertEquals(-12, HearingUiState.stepLevel(-15, up = true))
        assertEquals(-36, HearingUiState.stepLevel(-36, up = false))
        val top = HearingUiState(levelDb = -12)
        assertFalse(top.canLevelUp)
        assertTrue(top.canLevelDown)
        assertFalse(HearingUiState(levelDb = -36).canLevelDown)
    }

    @Test
    fun `buttons per phase`() {
        val ready = HearingUiState()
        assertEquals(HearingPrimary.START, ready.primary)
        assertEquals(HearingSecondary.PREVIEW, ready.secondary)
        assertNull(ready.heroValue)
        val previewing = ready.copy(outputActive = true)
        assertTrue(previewing.previewing)
        assertEquals(HearingSecondary.STOP_PREVIEW, previewing.secondary)
        val finished = HearingUiState(session = done(both = limit(15_000)))
        assertEquals(HearingPrimary.RETRY, finished.primary)
        assertNull(finished.secondary)
    }

    // ── 结果 ──

    @Test
    fun `done shows the better ear`() {
        val s = HearingUiState(session = done(left = limit(16_000), right = limit(15_500)))
        assertEquals("16.0", s.heroValue)
        assertEquals(HearingLine.Ears(limit(16_000), limit(15_500)), s.line)
        assertFalse(s.spreadWarning)
    }

    @Test
    fun `two ears 2 kHz apart get the warning`() {
        assertTrue(HearingUiState(session = done(left = limit(16_000), right = limit(14_000))).spreadWarning)
        assertFalse(HearingUiState(session = done(left = limit(16_000), right = limit(14_250))).spreadWarning)
    }

    @Test
    fun `an ear below 8 kHz counts as below 8 kHz for the spread warning`() {
        // 没听到 8 kHz 的那只耳朵只知道低于 8 kHz：另一耳要到 10 kHz 才确定差了 2 kHz 以上
        assertTrue(HearingUiState(session = done(left = limit(16_000), right = HearingOutcome.BelowFloor)).spreadWarning)
        assertTrue(HearingUiState(session = done(left = HearingOutcome.BelowFloor, right = limit(10_000))).spreadWarning)
        assertFalse(HearingUiState(session = done(left = HearingOutcome.BelowFloor, right = limit(9_500))).spreadWarning)
        assertFalse(
            HearingUiState(session = done(left = HearingOutcome.BelowFloor, right = HearingOutcome.BelowFloor)).spreadWarning,
        )
    }

    // ── 读数卡 ──

    @Test
    fun `separate results keep their cards after the route or plan changes`() {
        val separate = HearingUiState(
            session = done(left = limit(16_000), right = limit(15_000)),
            plan = HearingPlan.SEPARATE,
            route = OutputRoute.WIRED,
        )
        assertEquals(HearingPlan.SEPARATE, separate.resultPlan)
        // 拔掉耳机：选项退成双耳，卡片仍是左右耳
        val unplugged = separate.copy(route = OutputRoute.SPEAKER)
        assertEquals(HearingPlan.BOTH, unplugged.shownPlan)
        assertEquals(HearingPlan.SEPARATE, unplugged.resultPlan)
        // 选了下一次双耳一起
        val switched = separate.copy(plan = HearingPlan.BOTH)
        assertEquals(HearingPlan.BOTH, switched.shownPlan)
        assertEquals(HearingPlan.SEPARATE, switched.resultPlan)
    }

    @Test
    fun `both ears results keep their cards after switching to separate`() {
        val both = HearingUiState(session = done(both = limit(15_000)), plan = HearingPlan.SEPARATE, route = OutputRoute.SPEAKER)
        assertEquals(HearingPlan.BOTH, both.resultPlan)
        // 插上耳机再选左右分开
        val plugged = both.copy(route = OutputRoute.WIRED)
        assertEquals(HearingPlan.SEPARATE, plugged.shownPlan)
        assertEquals(HearingPlan.BOTH, plugged.resultPlan)
    }

    @Test
    fun `before and during a test the cards follow the plan`() {
        val ready = HearingUiState(plan = HearingPlan.SEPARATE, route = OutputRoute.WIRED)
        assertEquals(HearingPlan.SEPARATE, ready.resultPlan)
        assertEquals(HearingPlan.BOTH, ready.copy(route = OutputRoute.SPEAKER).resultPlan)
        val testing = HearingUiState(
            session = HearingSession().start(HearingPlan.BOTH, OutputRoute.WIRED),
            plan = HearingPlan.SEPARATE,
            route = OutputRoute.WIRED,
        )
        assertEquals(HearingPlan.BOTH, testing.resultPlan)
    }

    // ── 连点 ──

    @Test
    fun `answers within the tone switch are ignored`() {
        // 收掉包络 + 中间静音 + 再升上来
        assertEquals(250L, HearingSession.ANSWER_GUARD_MS)
        assertFalse(HearingSession.tooSoon(null, 0L))
        assertTrue(HearingSession.tooSoon(10_000L, 10_000L))
        assertTrue(HearingSession.tooSoon(10_000L, 10_249L))
        assertFalse(HearingSession.tooSoon(10_000L, 10_250L))
    }

    @Test
    fun `nothing above 8 kHz`() {
        val both = HearingUiState(session = done(both = HearingOutcome.BelowFloor))
        assertEquals(HearingLine.BelowFloor, both.line)
        assertNull(both.heroValue)
        val ears = HearingUiState(session = done(left = HearingOutcome.BelowFloor, right = HearingOutcome.BelowFloor))
        assertEquals(HearingLine.BelowFloor, ears.line)
        val oneEar = HearingUiState(session = done(left = HearingOutcome.BelowFloor, right = limit(12_000)))
        assertEquals("12.0", oneEar.heroValue)
        assertEquals(HearingLine.Ears(HearingOutcome.BelowFloor, limit(12_000)), oneEar.line)
    }

    @Test
    fun `reaching the ceiling adds the distortion note`() {
        val s = HearingUiState(session = done(both = HearingOutcome.Limit(19_750, 20_000, reachedCeiling = true)))
        assertTrue(s.ceilingNote)
        assertEquals("≥ 19.75", s.heroValue)
        assertFalse(HearingUiState(session = done(both = limit(15_000))).ceilingNote)
    }

    @Test
    fun `route notes`() {
        assertEquals(HearingRouteNote.SPEAKER, HearingUiState(route = OutputRoute.SPEAKER).routeNote)
        assertEquals(HearingRouteNote.BLUETOOTH, HearingUiState(route = OutputRoute.BLUETOOTH).routeNote)
        assertNull(HearingUiState(route = OutputRoute.WIRED).routeNote)
    }

    // ── 测试流程 ──

    @Test
    fun `separate ears test left then right from 8 kHz again`() {
        var s = HearingSession().start(HearingPlan.SEPARATE, null)
        assertEquals(Ear.LEFT, s.ear)
        assertEquals(8_000, s.probeHz)
        s = s.answerUntilNextEar(15_600)
        assertEquals(Ear.RIGHT, s.ear)
        assertEquals(8_000, s.probeHz)
        assertEquals(HearingOutcome.Limit(15_500, 16_000, reachedCeiling = false), s.left)
        assertTrue(s.testing)
        s = s.answerUntilNextEar(12_100)
        assertEquals(HearingPhase.DONE, s.phase)
        assertNull(s.ear)
        assertNull(s.probeHz)
        val right = s.right as HearingOutcome.Limit
        assertTrue("$right", right.lowHz <= 12_100 && 12_100 < right.highHz)
        assertFalse(right.reachedCeiling)
    }

    @Test
    fun `both ears test once`() {
        var s = HearingSession().start(HearingPlan.BOTH, null)
        assertEquals(Ear.BOTH, s.ear)
        s = s.answer(false)
        assertEquals(HearingPhase.DONE, s.phase)
        assertEquals(HearingOutcome.BelowFloor, s.both)
        assertEquals(1, s.search?.asked)
        assertSame(s, s.answer(true))
    }

    @Test
    fun `retry clears the previous results`() {
        val again = done(left = limit(16_000), right = limit(15_000)).start(HearingPlan.SEPARATE, null)
        assertNull(again.left)
        assertNull(again.right)
        assertTrue(again.testing)
    }

    @Test
    fun `ending mid test goes back to ready without a reason`() {
        val s = HearingSession().start(HearingPlan.SEPARATE, OutputRoute.WIRED).answerUntilNextEar(16_000).aborted()
        assertEquals(HearingPhase.IDLE, s.phase)
        assertNull(s.left)
        assertNull(s.interruption)
        assertEquals(HearingPlan.SEPARATE, s.plan)
        val finished = done(both = limit(15_000))
        assertSame(finished, finished.aborted())
    }

    @Test
    fun `the first playing route is remembered and a change aborts`() {
        var s = HearingSession().start(HearingPlan.BOTH, null)
        val (first, stop1) = s.onOutput(AudioOutputState.Playing(OutputRoute.WIRED))
        assertFalse(stop1)
        assertEquals(OutputRoute.WIRED, first.testRoute)
        s = first.answer(true)
        val (same, stop2) = s.onOutput(AudioOutputState.Playing(OutputRoute.WIRED))
        assertFalse(stop2)
        assertSame(s, same)
        val (changed, stop3) = s.onOutput(AudioOutputState.Playing(OutputRoute.BLUETOOTH))
        assertTrue(stop3)
        assertEquals(HearingPhase.IDLE, changed.phase)
        assertEquals(HearingInterruption.RouteChanged, changed.interruption)
        assertNull(changed.search)
    }

    @Test
    fun `separate ears turn into both ears once the sound turns out to come from the speaker`() {
        // 没在出声时「左右分开」靠的是猜出来的路由；真出声后发现是扬声器，就改成双耳一起，从 8 kHz 重新问
        val s = HearingSession().start(HearingPlan.SEPARATE, null).answer(true)
        for (route in listOf(OutputRoute.SPEAKER, OutputRoute.EARPIECE)) {
            val (next, stop) = s.onOutput(AudioOutputState.Playing(route))
            assertFalse(stop)
            assertTrue(next.testing)
            assertEquals(HearingPlan.BOTH, next.plan)
            assertEquals(Ear.BOTH, next.ear)
            assertEquals(HearingSearch(), next.search)
            assertEquals(route, next.testRoute)
            // 测完是双耳的结果，读数卡也按双耳分格
            val finished = next.answerUntilNextEar(15_600)
            assertEquals(HearingPhase.DONE, finished.phase)
            assertNull(finished.left)
            assertNull(finished.right)
            assertEquals(HearingOutcome.Limit(15_500, 16_000, reachedCeiling = false), finished.both)
            val ui = HearingUiState(session = finished, plan = HearingPlan.SEPARATE, route = OutputRoute.BLUETOOTH)
            assertEquals(HearingPlan.BOTH, ui.resultPlan)
        }
        // 真从耳机出来：照常分开测
        val (wired, _) = s.onOutput(AudioOutputState.Playing(OutputRoute.WIRED))
        assertEquals(HearingPlan.SEPARATE, wired.plan)
        assertEquals(Ear.LEFT, wired.ear)
        assertEquals(1, wired.search?.asked)
    }

    @Test
    fun `starting from a speaker preview never tests the ears separately`() {
        val s = HearingSession().start(HearingPlan.SEPARATE, OutputRoute.SPEAKER)
        assertEquals(HearingPlan.BOTH, s.plan)
        assertEquals(Ear.BOTH, s.ear)
        assertEquals(OutputRoute.SPEAKER, s.testRoute)
        val wired = HearingSession().start(HearingPlan.SEPARATE, OutputRoute.WIRED)
        assertEquals(HearingPlan.SEPARATE, wired.plan)
        assertEquals(Ear.LEFT, wired.ear)
    }

    @Test
    fun `starting from a preview takes its route right away`() {
        val s = HearingSession().start(HearingPlan.SEPARATE, OutputRoute.WIRED)
        val (next, stop) = s.onOutput(AudioOutputState.Playing(OutputRoute.SPEAKER))
        assertTrue(stop)
        assertEquals(HearingInterruption.RouteChanged, next.interruption)
    }

    @Test
    fun `system stops abort the test with the reason`() {
        val s = HearingSession().start(HearingPlan.SEPARATE, OutputRoute.WIRED).answer(true)
        for (reason in listOf(StopReason.BECOMING_NOISY, StopReason.FOCUS_LOST, StopReason.OPEN_FAILED, StopReason.STREAM_ERROR)) {
            val (next, stop) = s.onOutput(AudioOutputState.Idle(reason))
            assertFalse(stop)
            assertEquals(HearingPhase.IDLE, next.phase)
            assertEquals(HearingInterruption.Output(reason), next.interruption)
        }
    }

    @Test
    fun `our own stop and starting are not interruptions`() {
        val s = HearingSession().start(HearingPlan.BOTH, null)
        assertSame(s, s.onOutput(AudioOutputState.Idle(StopReason.REQUESTED)).first)
        assertSame(s, s.onOutput(AudioOutputState.Idle()).first)
        assertSame(s, s.onOutput(AudioOutputState.Starting).first)
        val finished = done(both = limit(15_000))
        assertSame(finished, finished.onOutput(AudioOutputState.Idle(StopReason.REQUESTED)).first)
    }

    @Test
    fun `a stopped preview only leaves the reason`() {
        val idle = HearingSession()
        val (next, stop) = idle.onOutput(AudioOutputState.Idle(StopReason.BECOMING_NOISY))
        assertFalse(stop)
        assertEquals(HearingPhase.IDLE, next.phase)
        assertEquals(HearingInterruption.Output(StopReason.BECOMING_NOISY), next.interruption)
        assertNull(next.clearNote().interruption)
        // 不在测时换设备不算打断
        assertSame(idle, idle.onOutput(AudioOutputState.Playing(OutputRoute.BLUETOOTH)).first)
    }

    @Test
    fun `starting a test clears the old reason`() {
        val s = HearingSession(interruption = HearingInterruption.RouteChanged).start(HearingPlan.BOTH, null)
        assertNull(s.interruption)
    }
}
