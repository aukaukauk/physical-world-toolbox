package dev.toolbox.feature.taptest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 记录、参照、作废原因怎么随快照变，状态标签和说明各显示什么。 */
class TapUiStateTest {

    private fun result(centroid: Double = 1000.0, peakDbfs: Double = -20.0, clipped: Boolean = false) = TapResult(
        dominantHz = centroid,
        peaks = emptyList(),
        centroidHz = centroid,
        bandDb = FloatArray(TapMath.BANDS) { -it.toFloat() },
        peakBand = 0,
        decay20Seconds = 0.05,
        decayBeyondCapture = false,
        peakDbfs = peakDbfs,
        snrDb = 40.0,
        clipped = clipped,
    )

    private fun TapSession.tap(r: TapResult = result()) = after(TapSnapshot(TapPhase.ARMED, result = r))

    @Test
    fun `results are numbered newest first and capped`() {
        var s = TapSession()
        repeat(25) { s = s.tap() }
        assertEquals(TapSession.MAX_HISTORY, s.history.size)
        assertEquals(25, s.current!!.number)
        assertEquals(6, s.history.last().number)
        assertEquals(26, s.nextNumber)
    }

    @Test
    fun `toggle reference sets and clears on the current tap`() {
        assertNull(TapSession().toggleReference().reference)
        var s = TapSession().tap()
        s = s.toggleReference()
        assertEquals(1, s.reference!!.number)
        s = s.toggleReference()
        assertNull(s.reference)
        s = s.toggleReference().tap()
        // 当前已经不是参照：再点是把参照换成当前这一下
        s = s.toggleReference()
        assertEquals(2, s.reference!!.number)
    }

    @Test
    fun `restarting clears the notice but keeps history and reference`() {
        val before = TapSession().tap().toggleReference().tap()
            .after(TapSnapshot(TapPhase.ARMED, notice = TapNotice.OVERLAP))
        assertEquals(TapNotice.OVERLAP, before.notice)
        val after = before.restarted()
        assertNull(after.notice)
        assertEquals(before.history, after.history)
        assertEquals(before.reference, after.reference)
        assertEquals(before.nextNumber, after.nextNumber)
        assertEquals(TapNote.HINT_CALIBRATING, TapUiState(listening = true, session = after).note)
    }

    @Test
    fun `reference survives being pushed out of the history`() {
        var s = TapSession().tap().toggleReference()
        repeat(30) { s = s.tap() }
        assertEquals(1, s.reference!!.number)
        assertTrue(s.history.none { it.number == 1 })
    }

    @Test
    fun `a void keeps its reason until the next capture or result`() {
        var s = TapSession().tap()
        s = s.after(TapSnapshot(TapPhase.ARMED, notice = TapNotice.OVERLAP))
        assertEquals(TapNotice.OVERLAP, s.notice)
        s = s.after(TapSnapshot(TapPhase.ARMED))
        assertEquals(TapNotice.OVERLAP, s.notice)
        s = s.after(TapSnapshot(TapPhase.CAPTURING))
        assertNull(s.notice)
        s = s.after(TapSnapshot(TapPhase.CALIBRATING, notice = TapNotice.INTERRUPTED))
        assertEquals(TapNotice.INTERRUPTED, s.notice)
        s = s.tap()
        assertNull(s.notice)
        assertEquals(2, s.history.size)
    }

    @Test
    fun `status follows listening and phase`() {
        assertEquals(TapStatus.IDLE, TapUiState().status)
        assertEquals(TapStatus.LAST, TapUiState(session = TapSession().tap()).status)
        assertEquals(TapStatus.PREPARING, TapUiState(listening = true).status)
        assertEquals(TapStatus.PREPARING, TapUiState(listening = true, snapshot = TapSnapshot(TapPhase.CALIBRATING)).status)
        assertEquals(TapStatus.ARMED, TapUiState(listening = true, snapshot = TapSnapshot(TapPhase.ARMED)).status)
        assertEquals(TapStatus.CAPTURING, TapUiState(listening = true, snapshot = TapSnapshot(TapPhase.CAPTURING)).status)
    }

    @Test
    fun `comparison only when a different tap is the reference`() {
        var s = TapSession().tap(result(1000.0)).toggleReference()
        assertNull(TapUiState(session = s).comparison)
        assertTrue(TapUiState(session = s).currentIsReference)
        s = s.tap(result(700.0))
        val state = TapUiState(session = s)
        assertFalse(state.currentIsReference)
        val c = state.comparison
        assertNotNull(c)
        assertEquals(0.7, c!!.centroidRatio, 1e-9)
        assertEquals(TapVerdict.DULLER, c.verdict)
        assertNull(state.compareWithReference(s.reference))
        assertNull(TapUiState(session = TapSession().tap()).comparison)
    }

    @Test
    fun `note prefers no signal, then voids, then clipping and force, then hints`() {
        val silent = TapSnapshot(TapPhase.CALIBRATING, noSignal = true)
        val voided = TapSession().tap().after(TapSnapshot(TapPhase.ARMED, notice = TapNotice.OVERLAP))
        assertEquals(TapNote.NO_SIGNAL, TapUiState(listening = true, snapshot = silent, session = voided).note)
        assertEquals(TapNote.OVERLAP, TapUiState(listening = true, session = voided).note)
        assertEquals(
            TapNote.INTERRUPTED,
            TapUiState(session = TapSession().after(TapSnapshot(TapPhase.CALIBRATING, notice = TapNotice.INTERRUPTED))).note,
        )
        assertEquals(TapNote.CLIPPED, TapUiState(session = TapSession().tap(result(clipped = true))).note)
        val loud = TapSession().tap(result(peakDbfs = -30.0)).toggleReference().tap(result(peakDbfs = -20.0))
        assertEquals(TapNote.FORCE, TapUiState(session = loud).note)
        assertEquals(10.0, TapUiState(session = loud).comparison!!.forceDeltaDb, 1e-9)

        val armed = TapSnapshot(TapPhase.ARMED)
        assertEquals(TapNote.HINT_IDLE, TapUiState().note)
        assertEquals(TapNote.HINT_CALIBRATING, TapUiState(listening = true).note)
        assertEquals(TapNote.HINT_CAPTURING, TapUiState(listening = true, snapshot = TapSnapshot(TapPhase.CAPTURING)).note)
        assertEquals(TapNote.HINT_ARMED, TapUiState(listening = true, snapshot = armed).note)
        assertEquals(TapNote.HINT_SET_REFERENCE, TapUiState(listening = true, snapshot = armed, session = TapSession().tap()).note)
        assertEquals(
            TapNote.HINT_COMPARE,
            TapUiState(listening = true, snapshot = armed, session = TapSession().tap().toggleReference()).note,
        )
        // 没在监听时不说「没有信号」
        assertEquals(TapNote.HINT_IDLE, TapUiState(listening = false, snapshot = silent).note)
    }

    @Test
    fun `level and trigger above ambient`() {
        val s = TapUiState(listening = true, snapshot = TapSnapshot(TapPhase.ARMED, levelDbfs = -50f, ambientDbfs = -62f, triggerDbfs = -42f))
        assertEquals(12f, s.levelAboveAmbientDb!!, 1e-4f)
        assertEquals(20f, s.triggerAboveAmbientDb!!, 1e-4f)
        assertNull(TapUiState().levelAboveAmbientDb)
        assertNull(TapUiState(listening = true, snapshot = TapSnapshot(TapPhase.CALIBRATING)).triggerAboveAmbientDb)
    }
}
