package dev.toolbox.feature.bounce

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 页面状态：结果和作废原因怎么随快照变，状态标签、说明、大读数各显示什么。 */
class BounceUiStateTest {

    private val result = BounceMath.analyze(doubleArrayOf(0.0, 0.6, 1.08, 1.464, 1.7712))!!

    @Test
    fun `done snapshot replaces the result and clears the notice`() {
        val p = BounceProgress(notice = BounceNotice.SINGLE).after(BounceSnapshot(BouncePhase.DONE, result = result))
        assertEquals(result, p.result)
        assertNull(p.notice)
        assertTrue(BounceProgress.done(BounceSnapshot(BouncePhase.DONE, result = result)))
        assertFalse(BounceProgress.done(BounceSnapshot(BouncePhase.TRACKING)))
    }

    @Test
    fun `a voided round keeps its reason until the next round starts`() {
        var p = BounceProgress()
        p = p.after(BounceSnapshot(BouncePhase.CALIBRATING, notice = BounceNotice.INTERRUPTED))
        assertEquals(BounceNotice.INTERRUPTED, p.notice)
        p = p.after(BounceSnapshot(BouncePhase.CALIBRATING))
        p = p.after(BounceSnapshot(BouncePhase.WAITING))
        assertEquals(BounceNotice.INTERRUPTED, p.notice)
        p = p.after(BounceSnapshot(BouncePhase.TRACKING, impacts = 1))
        assertNull(p.notice)
    }

    @Test
    fun `single notice shows while waiting for the next try`() {
        val p = BounceProgress().after(BounceSnapshot(BouncePhase.WAITING, notice = BounceNotice.SINGLE))
        val state = BounceUiState(listening = true, snapshot = BounceSnapshot(BouncePhase.WAITING), notice = p.notice)
        assertEquals(BounceNote.SINGLE, state.note)
        assertEquals(BounceStatus.WAITING, state.status)
    }

    @Test
    fun `status follows listening and phase`() {
        assertEquals(BounceStatus.IDLE, BounceUiState().status)
        assertEquals(BounceStatus.LAST, BounceUiState(result = result).status)
        assertEquals(BounceStatus.PREPARING, BounceUiState(listening = true).status)
        assertEquals(BounceStatus.PREPARING, BounceUiState(listening = true, snapshot = BounceSnapshot(BouncePhase.CALIBRATING)).status)
        assertEquals(BounceStatus.WAITING, BounceUiState(listening = true, snapshot = BounceSnapshot(BouncePhase.WAITING)).status)
        assertEquals(BounceStatus.TRACKING, BounceUiState(listening = true, snapshot = BounceSnapshot(BouncePhase.TRACKING)).status)
    }

    @Test
    fun `note prefers no signal, then voided rounds, then result warnings, then hints`() {
        val silent = BounceSnapshot(BouncePhase.CALIBRATING, noSignal = true)
        assertEquals(BounceNote.NO_SIGNAL, BounceUiState(listening = true, snapshot = silent, notice = BounceNotice.INTERRUPTED).note)
        assertEquals(BounceNote.INTERRUPTED, BounceUiState(listening = true, notice = BounceNotice.INTERRUPTED).note)
        assertEquals(BounceNote.TRUNCATED, BounceUiState(result = result.copy(truncated = true, droppedLeading = true)).note)
        assertEquals(BounceNote.LEADING, BounceUiState(result = result.copy(droppedLeading = true)).note)
        assertEquals(BounceNote.HINT_IDLE, BounceUiState(result = result).note)
        assertEquals(BounceNote.HINT_IDLE, BounceUiState().note)
        assertEquals(BounceNote.HINT_CALIBRATING, BounceUiState(listening = true).note)
        assertEquals(BounceNote.HINT_WAITING, BounceUiState(listening = true, snapshot = BounceSnapshot(BouncePhase.WAITING)).note)
        assertEquals(BounceNote.HINT_TRACKING, BounceUiState(listening = true, snapshot = BounceSnapshot(BouncePhase.TRACKING)).note)
        // 没在监听时数字静音不算（快照已经没了）
        assertEquals(BounceNote.HINT_IDLE, BounceUiState(snapshot = silent).note)
    }

    @Test
    fun `big reading is the live value while listening and the result otherwise`() {
        val tracking = BounceSnapshot(BouncePhase.TRACKING, impacts = 3, liveRestitution = 0.79)
        assertEquals(0.79, BounceUiState(listening = true, snapshot = tracking, result = result).displayRestitution!!, 0.0)
        assertNull(BounceUiState(listening = true, snapshot = BounceSnapshot(BouncePhase.WAITING)).displayRestitution)
        assertEquals(result.restitution!!, BounceUiState(result = result).displayRestitution!!, 0.0)
        assertNull(BounceUiState().displayRestitution)
    }

    @Test
    fun `level meter numbers are relative to ambient`() {
        val s = BounceUiState(snapshot = BounceSnapshot(BouncePhase.WAITING, levelDbfs = -50f, ambientDbfs = -62f, triggerDbfs = -42f))
        assertEquals(12f, s.levelAboveAmbientDb!!, 1e-6f)
        assertEquals(20f, s.triggerAboveAmbientDb!!, 1e-6f)
        assertNull(BounceUiState(snapshot = BounceSnapshot(BouncePhase.CALIBRATING)).levelAboveAmbientDb)
    }
}
