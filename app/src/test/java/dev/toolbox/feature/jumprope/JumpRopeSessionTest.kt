package dev.toolbox.feature.jumprope

import dev.toolbox.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JumpRopeSessionTest {

    private val run = JumpSnapshot(count = 42, cadence = 149.6, activeNanos = 75_000_000_000L, streak = 12, best = 30, inRun = true)

    @Test
    fun `stop keeps the count and resume continues from it`() {
        val counting = JumpRopeSession().toggle().onSnapshot(0, run)
        assertTrue(counting.counting)
        val stopped = counting.toggle()
        assertFalse(stopped.counting)
        assertEquals(run, stopped.snapshot)
        assertEquals(stopped, counting.stop())
        val resumed = stopped.toggle()
        assertTrue(resumed.counting)
        assertEquals(run.count, resumed.snapshot.count)
        assertEquals(run.best, resumed.snapshot.best)
        assertEquals(run.activeNanos, resumed.snapshot.activeNanos)
        assertEquals(0, resumed.epoch)
    }

    @Test
    fun `resume does not show the old run as still going`() {
        val resumed = JumpRopeSession().toggle().onSnapshot(0, run).toggle().toggle()
        assertTrue(resumed.counting)
        assertEquals(run.copy(inRun = false, streak = 0, cadence = null), resumed.snapshot)
        val s = JumpRopeUiState(counting = true, snapshot = resumed.snapshot)
        assertEquals(R.string.jumprope_status_waiting, s.statusLabel())
        assertEquals(JumpText(R.string.jumprope_hint_waiting_more), s.panelNote())
        assertNull(s.cadenceValue())
        assertEquals("42", s.heroValue())
        // 这一串其实没断：计数器下一份结果把它接回来
        assertEquals(run, resumed.onSnapshot(0, run).snapshot)
    }

    @Test
    fun `stop when not counting changes nothing`() {
        val idle = JumpRopeSession(snapshot = run)
        assertSame(idle, idle.stop())
    }

    @Test
    fun `clear is refused while counting or when there is nothing to clear`() {
        val counting = JumpRopeSession(counting = true, snapshot = run)
        assertFalse(counting.canClear)
        assertSame(counting, counting.clear())
        val empty = JumpRopeSession()
        assertFalse(empty.canClear)
        assertSame(empty, empty.clear())
    }

    @Test
    fun `clear empties the count and starts a new epoch`() {
        val stopped = JumpRopeSession(snapshot = run)
        assertTrue(stopped.canClear)
        val cleared = stopped.clear()
        assertEquals(JumpSnapshot.EMPTY, cleared.snapshot)
        assertEquals(1, cleared.epoch)
        assertFalse(cleared.counting)
    }

    @Test
    fun `a result from before the clear is dropped`() {
        val cleared = JumpRopeSession(snapshot = run).clear()
        assertSame(cleared, cleared.onSnapshot(0, run))
        val fresh = JumpSnapshot(count = 3, streak = 3, best = 3, inRun = true)
        assertEquals(fresh, cleared.onSnapshot(1, fresh).snapshot)
    }

    @Test
    fun `a late result right after stop is kept`() {
        val stopped = JumpRopeSession(snapshot = run)
        val later = run.copy(count = 43, streak = 13)
        assertEquals(later, stopped.onSnapshot(0, later).snapshot)
        assertFalse(stopped.onSnapshot(0, later).counting)
    }

    @Test
    fun `idle page shows dashes and the start button`() {
        val s = JumpRopeUiState()
        assertFalse(s.started)
        assertEquals(R.string.jumprope_start, s.primaryLabel())
        assertFalse(s.clearEnabled())
        assertEquals(R.string.jumprope_status_idle, s.statusLabel())
        assertEquals(JumpText(R.string.jumprope_hint_idle), s.panelNote())
        assertNull(s.heroValue())
        assertNull(s.cadenceValue())
        assertNull(s.durationValue())
        assertNull(s.bestValue())
    }

    @Test
    fun `counting before a run waits for three jumps`() {
        val s = JumpRopeUiState(counting = true)
        assertTrue(s.started)
        assertEquals(R.string.jumprope_stop, s.primaryLabel())
        assertFalse(s.clearEnabled())
        assertEquals(R.string.jumprope_status_waiting, s.statusLabel())
        assertEquals(JumpText(R.string.jumprope_hint_waiting), s.panelNote())
        assertEquals("0", s.heroValue())
        assertNull(s.cadenceValue())
        assertEquals("0:00", s.durationValue())
        assertEquals("0", s.bestValue())
    }

    @Test
    fun `counting in a run shows streak cadence and time`() {
        val s = JumpRopeUiState(counting = true, snapshot = run)
        assertEquals(R.string.jumprope_status_counting, s.statusLabel())
        assertEquals(JumpText(R.string.jumprope_hint_counting, listOf(12, 30)), s.panelNote())
        assertEquals("42", s.heroValue())
        assertEquals("150", s.cadenceValue())
        assertEquals("1:15", s.durationValue())
        assertEquals("30", s.bestValue())
    }

    @Test
    fun `a broken run while counting asks to keep jumping`() {
        val s = JumpRopeUiState(counting = true, snapshot = run.copy(cadence = null, streak = 0, inRun = false))
        assertEquals(R.string.jumprope_status_waiting, s.statusLabel())
        assertEquals(JumpText(R.string.jumprope_hint_waiting_more), s.panelNote())
        assertEquals("42", s.heroValue())
        assertNull(s.cadenceValue())
    }

    @Test
    fun `stopped page offers resume and clear`() {
        val s = JumpRopeUiState(snapshot = run)
        assertEquals(R.string.jumprope_resume, s.primaryLabel())
        assertTrue(s.clearEnabled())
        assertEquals(R.string.jumprope_status_stopped, s.statusLabel())
        assertEquals(JumpText(R.string.jumprope_hint_stopped, listOf(42, 30)), s.panelNote())
        assertEquals("42", s.heroValue())
    }

    @Test
    fun `stopping without a single jump goes back to idle`() {
        val s = JumpRopeUiState(snapshot = JumpSnapshot.EMPTY)
        assertEquals(R.string.jumprope_start, s.primaryLabel())
        assertEquals(R.string.jumprope_status_idle, s.statusLabel())
    }
}
