package dev.toolbox.feature.friction

import dev.toolbox.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FrictionSessionTest {

    private val lockedEvent = SlipEvent.Locked(angleDeg = 25.3, mu = 0.4727, kineticMu = 0.35, fast = false)

    private fun lifting(history: List<FrictionRecord> = emptyList()) =
        FrictionSession(stage = FrictionStage.LIFTING, history = history)

    @Test
    fun `start clears the last outcome and stop leaves no outcome`() {
        val done = FrictionSession(outcome = FrictionOutcome.TooSteep)
        val started = done.toggle()
        assertEquals(FrictionStage.LIFTING, started.stage)
        assertNull(started.outcome)
        val stopped = started.toggle()
        assertEquals(FrictionStage.IDLE, stopped.stage)
        assertNull(stopped.outcome)
        assertEquals(stopped, started.stop())
    }

    @Test
    fun `stop when idle changes nothing`() {
        val idle = FrictionSession(outcome = FrictionOutcome.NotFlat)
        assertSame(idle, idle.stop())
    }

    @Test
    fun `a lock is numbered and goes to the front of the history`() {
        val first = lifting().onEvent(lockedEvent)
        assertEquals(FrictionStage.IDLE, first.stage)
        val record = (first.outcome as FrictionOutcome.Locked).record
        assertEquals(FrictionRecord(1, 25.3, 0.4727, kineticMu = 0.35), record)
        assertEquals(listOf(record), first.history)

        val second = first.toggle().onEvent(SlipEvent.Locked(20.0, 0.364, null, fast = true, manual = true))
        assertEquals(listOf(2, 1), second.history.map { it.number })
        assertTrue(second.history.first().fast)
        assertTrue(second.history.first().manual)
    }

    @Test
    fun `too steep and not flat end the lift without adding history`() {
        val steep = lifting().onEvent(SlipEvent.TooSteep)
        assertEquals(FrictionStage.IDLE, steep.stage)
        assertEquals(FrictionOutcome.TooSteep, steep.outcome)
        assertTrue(steep.history.isEmpty())
        assertEquals(FrictionOutcome.NotFlat, lifting().onEvent(SlipEvent.NotFlat).outcome)
    }

    @Test
    fun `events after stopping are ignored`() {
        val idle = FrictionSession()
        assertSame(idle, idle.onEvent(lockedEvent))
    }

    @Test
    fun `history keeps the newest 50`() {
        var s = FrictionSession()
        repeat(55) { s = s.toggle().onEvent(lockedEvent) }
        assertEquals(FrictionSession.MAX_HISTORY, s.history.size)
        assertEquals(55, s.history.first().number)
        assertEquals(6, s.history.last().number)
    }

    @Test
    fun `clear only works when not lifting`() {
        val done = lifting().onEvent(lockedEvent)
        val cleared = done.clear()
        assertTrue(cleared.history.isEmpty())
        assertNull(cleared.outcome)
        val busy = lifting(done.history)
        assertSame(busy, busy.clear())
    }

    // ---- 界面状态 ----

    private val record = FrictionRecord(3, 25.3, 0.4727, kineticMu = 0.35)
    private val live = FrictionLive(angleDeg = 18.4, mu = 0.33, liftRate = 2.1, sliding = false)

    private fun liftingState(live: FrictionLive?) = FrictionUiState(stage = FrictionStage.LIFTING, live = live)

    @Test
    fun `status label follows the stage, the live angle and the outcome`() {
        assertEquals(R.string.friction_status_idle, FrictionUiState().statusLabel())
        assertEquals(R.string.friction_status_last, FrictionUiState(history = listOf(record)).statusLabel())
        assertEquals(R.string.friction_status_starting, liftingState(null).statusLabel())
        assertEquals(R.string.friction_status_waiting, liftingState(live.copy(angleDeg = 2.9)).statusLabel())
        assertEquals(R.string.friction_status_lifting, liftingState(live).statusLabel())
        assertEquals(R.string.friction_status_sliding, liftingState(live.copy(sliding = true)).statusLabel())
        assertEquals(
            R.string.friction_status_locked,
            FrictionUiState(history = listOf(record), outcome = FrictionOutcome.Locked(record)).statusLabel(),
        )
        assertEquals(R.string.friction_status_too_steep, FrictionUiState(outcome = FrictionOutcome.TooSteep).statusLabel())
        assertEquals(R.string.friction_status_not_flat, FrictionUiState(outcome = FrictionOutcome.NotFlat).statusLabel())
    }

    @Test
    fun `buttons change with the stage`() {
        assertEquals(R.string.friction_start, FrictionUiState().primaryLabel())
        assertEquals(R.string.friction_start, FrictionUiState(outcome = FrictionOutcome.NotFlat).primaryLabel())
        assertEquals(R.string.friction_again, FrictionUiState(outcome = FrictionOutcome.TooSteep).primaryLabel())
        assertEquals(R.string.friction_again, FrictionUiState(outcome = FrictionOutcome.Locked(record)).primaryLabel())
        assertEquals(R.string.friction_stop, liftingState(live).primaryLabel())

        assertEquals(R.string.friction_clear, FrictionUiState().secondaryLabel())
        assertFalse(FrictionUiState().secondaryEnabled())
        assertTrue(FrictionUiState(history = listOf(record)).secondaryEnabled())

        assertEquals(R.string.friction_lock, liftingState(live).secondaryLabel())
        assertTrue(liftingState(live).secondaryEnabled())
        assertFalse(liftingState(null).secondaryEnabled())
        assertFalse(liftingState(live.copy(angleDeg = 2.0)).secondaryEnabled())
    }

    @Test
    fun `readings show live values while lifting and the result afterwards`() {
        val l = liftingState(live)
        assertEquals("0.33", l.heroValue())
        assertEquals("18.4°", l.angleValue())
        assertEquals("2.1", l.rateValue())
        assertNull(l.kineticValue())
        assertNull(liftingState(null).heroValue())
        assertNull(liftingState(live.copy(liftRate = null)).rateValue())

        val locked = FrictionUiState(history = listOf(record), outcome = FrictionOutcome.Locked(record))
        assertEquals("0.47", locked.heroValue())
        assertEquals("25.3°", locked.angleValue())
        assertNull(locked.rateValue())
        assertEquals("0.35", locked.kineticValue())

        // 停止过（没有新结局）时显示历史里最近的一次；太陡时什么都不显示
        assertEquals("0.47", FrictionUiState(history = listOf(record)).heroValue())
        val steep = FrictionUiState(history = listOf(record), outcome = FrictionOutcome.TooSteep)
        assertNull(steep.heroValue())
        assertNull(steep.angleValue())
        assertNull(FrictionUiState().heroValue())
    }

    @Test
    fun `average needs two results`() {
        assertNull(FrictionUiState(history = listOf(record)).average)
        val two = FrictionUiState(history = listOf(record, record.copy(number = 2, mu = 0.4473)))
        assertEquals(0.46, two.average!!, 1e-9)
    }

    @Test
    fun `notes while lifting`() {
        assertEquals(emptyList<FrictionText>(), liftingState(null).panelNotes())
        assertEquals(listOf(FrictionText(R.string.friction_hint_slowly)), liftingState(live.copy(angleDeg = 1.0)).panelNotes())
        assertEquals(listOf(FrictionText(R.string.friction_hint_slowly)), liftingState(live.copy(liftRate = null)).panelNotes())
        assertEquals(
            listOf(FrictionText(R.string.friction_hint_lifting, listOf("2.1")), FrictionText(R.string.friction_hint_manual_how)),
            liftingState(live).panelNotes(),
        )
        assertEquals(listOf(FrictionText(R.string.friction_hint_too_fast)), liftingState(live.copy(liftRate = 5.2)).panelNotes())
        assertEquals(emptyList<FrictionText>(), liftingState(live.copy(sliding = true)).panelNotes())
    }

    @Test
    fun `notes after a result`() {
        assertEquals(listOf(FrictionText(R.string.friction_hint_idle)), FrictionUiState().panelNotes())
        assertEquals(
            listOf(FrictionText(R.string.friction_hint_locked, listOf("25.3°"))),
            FrictionUiState(outcome = FrictionOutcome.Locked(record)).panelNotes(),
        )
        assertEquals(
            listOf(FrictionText(R.string.friction_hint_locked, listOf("25.3°")), FrictionText(R.string.friction_hint_fast)),
            FrictionUiState(outcome = FrictionOutcome.Locked(record.copy(fast = true))).panelNotes(),
        )
        assertEquals(
            listOf(FrictionText(R.string.friction_hint_manual)),
            FrictionUiState(outcome = FrictionOutcome.Locked(record.copy(manual = true))).panelNotes(),
        )
        assertEquals(listOf(FrictionText(R.string.friction_hint_too_steep)), FrictionUiState(outcome = FrictionOutcome.TooSteep).panelNotes())
        assertEquals(listOf(FrictionText(R.string.friction_hint_not_flat)), FrictionUiState(outcome = FrictionOutcome.NotFlat).panelNotes())
    }
}
