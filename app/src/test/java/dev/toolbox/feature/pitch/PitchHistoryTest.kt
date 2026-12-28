package dev.toolbox.feature.pitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchHistoryTest {
    private fun voiced(hz: Double) = PitchFrame(PitchFrameStatus.PITCHED, PitchEstimate(hz, 0.95f), 0.95f, 0.02)
    private val quiet = PitchFrame(PitchFrameStatus.QUIET, null, null, 0.02)

    @Test
    fun `octaves take the same height`() {
        val speech = CurveWindow.SPEECH
        fun at(hz: Double) = CurveMath.fraction(hz, speech.low.toFloat(), speech.high.toFloat())
        assertEquals(0f, at(75.0), 1e-6f)
        assertEquals(0.5f, at(150.0), 1e-6f)
        assertEquals(1f, at(300.0), 1e-6f)
        assertTrue(at(600.0) > 1f)
    }

    @Test
    fun `window stays on speech, follows higher sounds and ignores strays`() {
        val speech = CurveWindow.SPEECH
        fun window(vararg hz: Double, previous: CurveWindow = speech) = CurveMath.window(FloatArray(hz.size) { hz[it].toFloat() }, previous)
        assertEquals(speech, window(80.0, 170.0, 290.0))
        val singing = window(392.0, 587.3)
        assertEquals(4, singing.high - singing.low)
        // 曲线大致在中间，不贴边
        assertEquals(0.5f, CurveMath.fraction(480.0, singing.low.toFloat(), singing.high.toFloat()), 0.15f)
        for (hz in listOf(392.0, 587.3)) assertTrue(CurveMath.fraction(hz, singing.low.toFloat(), singing.high.toFloat()) in 0.02f..0.98f)
        // 没有声音时不动；回到说话的范围就回到默认
        assertEquals(singing, window(Double.NaN, previous = singing))
        assertEquals(speech, window(170.0, previous = singing))
        // 200 个点里错 3 个，纵轴不动
        val mostly = DoubleArray(200) { if (it in 50..52) 3_000.0 else 170.0 }
        assertEquals(speech, window(*mostly))
        // 最宽的情况也装得下
        val wide = window(30.0, 4_000.0)
        assertTrue(CurveMath.fraction(30.0, wide.low.toFloat(), wide.high.toFloat()) > 0f)
        assertTrue(CurveMath.fraction(4_000.0, wide.low.toFloat(), wide.high.toFloat()) < 1f)
    }

    @Test
    fun `marks are few round numbers inside the window`() {
        assertEquals(listOf(100, 150, 200, 250), CurveMath.marks(CurveWindow.SPEECH))
        for (low in -4..8) for (span in 4..16) {
            val window = CurveWindow(low, low + span)
            val marks = CurveMath.marks(window)
            assertTrue("$window $marks", marks.size in 1..CurveMath.MAX_MARKS)
            assertEquals(marks.sorted().distinct(), marks)
        }
    }

    @Test
    fun `percentile interpolates`() {
        val sorted = doubleArrayOf(100.0, 110.0, 120.0, 130.0, 140.0)
        assertEquals(120.0, CurveMath.percentile(sorted, 0.5), 1e-9)
        assertEquals(104.0, CurveMath.percentile(sorted, 0.1), 1e-9)
        assertEquals(140.0, CurveMath.percentile(sorted, 1.0), 1e-9)
        assertEquals(110.0, CurveMath.percentile(sorted, 0.5, size = 3), 1e-9)
    }

    @Test
    fun `formats`() {
        assertEquals("172", CurveMath.formatHz(171.6))
        assertEquals("148–198", CurveMath.formatRange(148.2, 197.6))
    }

    @Test
    fun `trace scrolls and breaks on silence`() {
        val history = PitchHistory()
        history.update(voiced(150.0))
        history.update(quiet)
        val out = history.update(voiced(150.0)).curve.values
        assertEquals(PitchHistory.TRACE_POINTS, out.size)
        assertEquals(150f, out[out.size - 1], 0.01f)
        assertTrue(out[out.size - 2].isNaN())
        assertEquals(150f, out[out.size - 3], 0.01f)
        assertTrue(out[0].isNaN())
    }

    @Test
    fun `a single octave error does not reach the trace`() {
        val history = PitchHistory()
        repeat(5) { history.update(voiced(140.0)) }
        val jump = history.update(voiced(280.0))
        assertEquals(140f, jump.curve.values.last(), 0.01f)
    }

    @Test
    fun `stats need half a second of voice`() {
        val history = PitchHistory()
        repeat(24) { assertNull(history.update(voiced(150.0)).stats) }
        assertNotNull(history.update(voiced(150.0)).stats)
    }

    @Test
    fun `stats give median and the middle eighty percent`() {
        val history = PitchHistory()
        // 100 到 199 Hz 各一帧，中间夹着停顿（停顿不算）
        var last: PitchHistorySnapshot? = null
        for (hz in 100 until 200) {
            history.update(quiet)
            history.update(quiet)
            history.update(quiet)
            history.update(quiet)
            history.update(quiet)
            history.update(quiet)
            last = history.update(voiced(hz.toDouble()))
        }
        val stats = last!!.stats!!
        assertEquals(149.5, stats.medianHz, 1e-9)
        assertEquals(109.9, stats.lowHz, 1e-9)
        assertEquals(189.1, stats.highHz, 1e-9)
        assertEquals(2.0, stats.voicedSeconds, 1e-9)
    }

    @Test
    fun `clear empties everything`() {
        val history = PitchHistory()
        repeat(40) { history.update(voiced(800.0)) }
        assertTrue(history.snapshot().window != CurveWindow.SPEECH)
        history.clear()
        val out = history.snapshot()
        assertTrue(out.curve.values.all { it.isNaN() })
        assertEquals(CurveWindow.SPEECH, out.window)
        assertNull(out.stats)
    }
}
