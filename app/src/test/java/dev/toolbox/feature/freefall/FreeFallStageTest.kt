package dev.toolbox.feature.freefall

import dev.toolbox.R
import dev.toolbox.ui.haptics.HapticKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeFallStageTest {

    @Test
    fun `next stage covers every combination`() {
        assertEquals(FreeFallStage.CONFIRM, nextStage(FreeFallStage.IDLE, acknowledged = false))
        assertEquals(FreeFallStage.ARMED, nextStage(FreeFallStage.IDLE, acknowledged = true))
        assertEquals(FreeFallStage.ARMED, nextStage(FreeFallStage.CONFIRM, acknowledged = false))
        assertEquals(FreeFallStage.ARMED, nextStage(FreeFallStage.CONFIRM, acknowledged = true))
        assertEquals(FreeFallStage.IDLE, nextStage(FreeFallStage.ARMED, acknowledged = false))
        assertEquals(FreeFallStage.IDLE, nextStage(FreeFallStage.ARMED, acknowledged = true))
    }

    @Test
    fun `back only leaves the confirmation`() {
        assertEquals(FreeFallStage.IDLE, backStage(FreeFallStage.CONFIRM))
        assertEquals(FreeFallStage.IDLE, backStage(FreeFallStage.IDLE))
        assertEquals(FreeFallStage.ARMED, backStage(FreeFallStage.ARMED))
    }

    @Test
    fun `first start asks for confirmation and later starts do not`() {
        val confirm = FreeFallSession().next()
        assertEquals(FreeFallStage.CONFIRM, confirm.stage)
        assertFalse(confirm.acknowledged)
        val armed = confirm.next()
        assertEquals(FreeFallStage.ARMED, armed.stage)
        assertTrue(armed.acknowledged)
        val cancelled = armed.next()
        assertEquals(FreeFallStage.IDLE, cancelled.stage)
        assertEquals(FreeFallStage.ARMED, cancelled.next().stage)
    }

    @Test
    fun `backing out of the confirmation does not count as confirmed`() {
        val backed = FreeFallSession().next().back()
        assertEquals(FreeFallStage.IDLE, backed.stage)
        assertEquals(FreeFallStage.CONFIRM, backed.next().stage)
    }

    @Test
    fun `cancel stops a measurement but keeps the confirmation open`() {
        val armed = FreeFallSession(stage = FreeFallStage.ARMED, acknowledged = true)
        assertEquals(FreeFallStage.IDLE, armed.cancel().stage)
        val confirm = FreeFallSession(stage = FreeFallStage.CONFIRM)
        assertSame(confirm, confirm.cancel())
        val idle = FreeFallSession()
        assertSame(idle, idle.cancel())
    }

    @Test
    fun `a landing records a result and returns to idle`() {
        val armed = FreeFallSession(stage = FreeFallStage.ARMED, acknowledged = true)
        val done = armed.onEvent(FallEvent.Landed(451_600_000L, 2_500_000L))
        assertEquals(FreeFallStage.IDLE, done.stage)
        assertEquals(listOf(FallRecord(1, 451_600_000L, 2_500_000L)), done.history)
        assertEquals(FallOutcome.Measured(FallRecord(1, 451_600_000L, 2_500_000L)), done.outcome)
        assertEquals(1, done.outcomeCount)
        val second = done.next().onEvent(FallEvent.Landed(300_000_000L, 2_500_000L))
        assertEquals(listOf(2, 1), second.history.map { it.number })
        assertEquals(2, second.outcomeCount)
    }

    @Test
    fun `a rejection keeps the history and returns to idle`() {
        val history = listOf(FallRecord(1, 400_000_000L, 5_000_000L))
        val armed = FreeFallSession(stage = FreeFallStage.ARMED, acknowledged = true, history = history)
        val done = armed.onEvent(FallEvent.Rejected(FallReject.THROWN))
        assertEquals(FreeFallStage.IDLE, done.stage)
        assertEquals(history, done.history)
        assertEquals(FallOutcome.Discarded(FallReject.THROWN), done.outcome)
        assertEquals(1, done.outcomeCount)
    }

    @Test
    fun `events after cancelling are ignored`() {
        val idle = FreeFallSession(acknowledged = true)
        assertSame(idle, idle.onEvent(FallEvent.Landed(400_000_000L, 5_000_000L)))
        val confirm = FreeFallSession(stage = FreeFallStage.CONFIRM)
        assertSame(confirm, confirm.onEvent(FallEvent.Rejected(FallReject.TIMEOUT)))
    }

    @Test
    fun `starting again clears the previous outcome but keeps the history`() {
        val done = FreeFallSession(stage = FreeFallStage.ARMED, acknowledged = true)
            .onEvent(FallEvent.Landed(400_000_000L, 5_000_000L))
        val again = done.next()
        assertEquals(FreeFallStage.ARMED, again.stage)
        assertNull(again.outcome)
        assertEquals(1, again.history.size)
        assertEquals(done.outcomeCount, again.outcomeCount)
    }

    @Test
    fun `history keeps the newest fifty`() {
        var session = FreeFallSession(acknowledged = true)
        repeat(FreeFallSession.MAX_HISTORY + 5) {
            session = session.next().onEvent(FallEvent.Landed(200_000_000L + it * 1_000_000L, 5_000_000L))
        }
        assertEquals(FreeFallSession.MAX_HISTORY, session.history.size)
        assertEquals(FreeFallSession.MAX_HISTORY + 5, session.history.first().number)
        assertEquals(6, session.history.last().number)
    }

    @Test
    fun `clear empties history and outcome but not while measuring`() {
        val done = FreeFallSession(stage = FreeFallStage.ARMED, acknowledged = true)
            .onEvent(FallEvent.Landed(400_000_000L, 5_000_000L))
        val cleared = done.clear()
        assertTrue(cleared.history.isEmpty())
        assertNull(cleared.outcome)
        assertTrue(cleared.acknowledged)
        val armed = done.next()
        assertSame(armed, armed.clear())
    }

    @Test
    fun `outcome haptic confirms a result and rejects a discard`() {
        val record = FallRecord(1, 400_000_000L, 5_000_000L)
        assertEquals(HapticKind.CONFIRM, FreeFallUiState(outcome = FallOutcome.Measured(record)).outcomeHaptic())
        for (reason in FallReject.entries) {
            assertEquals(HapticKind.REJECT, FreeFallUiState(outcome = FallOutcome.Discarded(reason)).outcomeHaptic())
        }
        assertNull(FreeFallUiState().outcomeHaptic())
    }

    @Test
    fun `ui state exposes only a measured result`() {
        val record = FallRecord(1, 400_000_000L, 5_000_000L)
        assertEquals(record, FreeFallUiState(outcome = FallOutcome.Measured(record)).result)
        assertNull(FreeFallUiState(outcome = FallOutcome.Discarded(FallReject.NO_IMPACT)).result)
        assertTrue(FreeFallUiState(stage = FreeFallStage.ARMED).armed)
        assertFalse(FreeFallUiState(stage = FreeFallStage.CONFIRM).armed)
    }

    @Test
    fun `labels and notes while idle follow the last outcome`() {
        val record = FallRecord(3, 451_600_000L, 2_500_000L)
        val none = FreeFallUiState()
        assertEquals(R.string.freefall_start, none.primaryLabel())
        assertEquals(R.string.freefall_status_idle, none.statusLabel())
        assertEquals(FallText(R.string.freefall_hint_idle), none.panelNote())

        val measured = FreeFallUiState(outcome = FallOutcome.Measured(record))
        assertEquals(R.string.freefall_again, measured.primaryLabel())
        assertEquals(R.string.freefall_status_result, measured.statusLabel())
        assertEquals(
            FallText(
                R.string.freefall_hint_result,
                listOf(FreeFallMath.formatThree(record.fallSeconds), FreeFallMath.formatTwo(record.impactSpeed)),
            ),
            measured.panelNote(),
        )

        val notes = mapOf(
            FallReject.THROWN to R.string.freefall_reject_thrown,
            FallReject.NO_IMPACT to R.string.freefall_reject_no_impact,
            FallReject.TOO_LONG to R.string.freefall_reject_too_long,
            FallReject.TIMEOUT to R.string.freefall_reject_timeout,
        )
        assertEquals(FallReject.entries.toSet(), notes.keys)
        for ((reason, note) in notes) {
            val discarded = FreeFallUiState(outcome = FallOutcome.Discarded(reason))
            assertEquals(R.string.freefall_again, discarded.primaryLabel())
            assertEquals(R.string.freefall_status_discarded, discarded.statusLabel())
            assertEquals(FallText(note), discarded.panelNote())
        }
    }

    @Test
    fun `labels and notes while armed follow the detector phase`() {
        fun armed(phase: FallPhase?) = FreeFallUiState(stage = FreeFallStage.ARMED, live = phase?.let { FallLive(it) })
        val expected = listOf(
            Triple(null, R.string.freefall_status_starting, R.string.freefall_hint_settling),
            Triple(FallPhase.SETTLING, R.string.freefall_status_settling, R.string.freefall_hint_settling),
            Triple(FallPhase.READY, R.string.freefall_status_ready, R.string.freefall_hint_release),
            Triple(FallPhase.FALLING, R.string.freefall_status_falling, R.string.freefall_hint_release),
        )
        assertEquals(FallPhase.entries.size + 1, expected.size)
        for ((phase, status, note) in expected) {
            val state = armed(phase)
            assertEquals(R.string.freefall_cancel, state.primaryLabel())
            assertEquals(status, state.statusLabel())
            assertEquals(FallText(note), state.panelNote())
        }
        // 测量中不看上一次的结局（开始新的一次时 outcome 已清，这里防的是以后漏清）
        val stale = FreeFallUiState(
            stage = FreeFallStage.ARMED,
            outcome = FallOutcome.Discarded(FallReject.THROWN),
            live = FallLive(FallPhase.READY),
        )
        assertEquals(R.string.freefall_cancel, stale.primaryLabel())
        assertEquals(R.string.freefall_status_ready, stale.statusLabel())
        assertEquals(FallText(R.string.freefall_hint_release), stale.panelNote())
    }

    @Test
    fun `the confirmation asks to start once confirmed`() {
        assertEquals(R.string.freefall_start_confirmed, FreeFallUiState(stage = FreeFallStage.CONFIRM).primaryLabel())
        val after = FreeFallUiState(stage = FreeFallStage.CONFIRM, outcome = FallOutcome.Discarded(FallReject.TIMEOUT))
        assertEquals(R.string.freefall_start_confirmed, after.primaryLabel())
    }
}
