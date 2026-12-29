package dev.toolbox.feature.pitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PitchHistoryTest {
    private fun voiced(hz: Double) = PitchFrame(PitchFrameStatus.PITCHED, PitchEstimate(hz, 0.95f), 0.95f, 0.02)
    private val quiet = PitchFrame(PitchFrameStatus.QUIET, null, null, 0.02)

    private fun CurveWindow.at(hz: Double) = CurveMath.fraction(hz, low.toFloat(), high.toFloat())

    private fun window(vararg hz: Double, previous: CurveWindow = CurveWindow.SPEECH) =
        CurveMath.window(FloatArray(hz.size) { hz[it].toFloat() }, previous)

    @Test
    fun `equal steps in hertz take the same height`() {
        val speech = CurveWindow.SPEECH
        assertEquals(listOf(100, 150, 200, 250), CurveMath.marks(speech))
        CurveMath.marks(speech).forEachIndexed { i, hz -> assertEquals(0.2f * (i + 1), speech.at(hz.toDouble()), 1e-6f) }
        assertTrue(speech.at(600.0) > 1f)
    }

    @Test
    fun `window stays on speech, follows higher sounds and ignores strays`() {
        val speech = CurveWindow.SPEECH
        assertEquals(speech, window(80.0, 170.0, 290.0))
        val singing = window(392.0, 587.3)
        assertEquals(250, singing.high - singing.low)
        // 曲线大致在中间，不贴边
        assertEquals(0.5f, singing.at(490.0), 0.15f)
        for (hz in listOf(392.0, 587.3)) assertTrue(singing.at(hz) in 0.02f..0.98f)
        // 没有声音时不动；回到说话的范围就回到默认
        assertEquals(singing, window(Double.NaN, previous = singing))
        assertEquals(speech, window(170.0, previous = singing))
        // 200 个点里错 3 个，纵轴不动
        val mostly = DoubleArray(200) { if (it in 50..52) 3_000.0 else 170.0 }
        assertEquals(speech, window(*mostly))
    }

    @Test
    fun `window does not move while the sound still fits`() {
        val first = window(500.0, 520.0)
        assertEquals(first, window(500.0, first.high - 10.0, previous = first))
        // 宽的纵轴在声音变窄之后收回来
        val wide = window(200.0, 1_500.0)
        assertTrue(wide.stepHz > first.stepHz)
        assertEquals(first.stepHz, window(500.0, 520.0, previous = wide).stepHz)
    }

    @Test
    fun `any sound the detector can report fits`() {
        for (from in 30..4_000 step 37) for (span in listOf(0, 40, 300, 1_000, 3_900)) {
            val window = window(from.toDouble(), (from + span).toDouble())
            assertTrue("$window", window.at(from.toDouble()) in 0f..1f && window.at((from + span).toDouble()) in 0f..1f)
            assertTrue("$window", window.low >= 0 && window.low % window.stepHz == 0)
            assertEquals(CurveMath.DIVISIONS - 1, CurveMath.marks(window).size)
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

    /** 纵轴和统计是逐帧增减着算的，和每帧把整段重新排一遍的结果对照。 */
    @Test
    fun `window and stats match sorting everything again`() {
        val random = Random(5)
        val history = PitchHistory()
        val spoken = ArrayDeque<Double>()
        var window = CurveWindow.SPEECH
        repeat(8_000) { i ->
            // 一段高一段低，中间有停顿，还有一次停得比整条曲线长；统计的 3000 个点也滚过去好几遍
            val silent = i % 97 > 80 || i in 5_000..5_600
            val center = if (i / 700 % 2 == 0) 170.0 else 700.0
            val out = history.update(if (silent) quiet else voiced(center * (0.9 + 0.2 * random.nextDouble())))

            window = CurveMath.window(out.curve.values, window)
            assertEquals("第 $i 帧", window, out.window)

            val point = out.curve.values.last()
            if (!point.isNaN()) spoken.addLast(point.toDouble())
            while (spoken.size > PitchHistory.STATS_POINTS) spoken.removeFirst()
            if (i % 40 == 0 && i > 100) {
                val sorted = spoken.sorted().toDoubleArray()
                val stats = out.stats!!
                assertEquals(CurveMath.percentile(sorted, 0.5), stats.medianHz, 1e-3)
                assertEquals(CurveMath.percentile(sorted, CurveMath.RANGE_LOW_PERCENTILE), stats.lowHz, 1e-3)
                assertEquals(CurveMath.percentile(sorted, CurveMath.RANGE_HIGH_PERCENTILE), stats.highHz, 1e-3)
            }
        }
    }

    /** 一个点都没有时总是同一份：图和页面靠它知道没有新东西。 */
    @Test
    fun `an empty curve is always the same object`() {
        val history = PitchHistory()
        assertSame(PitchCurve.EMPTY, history.update(quiet).curve)
        assertTrue(history.update(voiced(150.0)).curve.traced)
        repeat(PitchHistory.TRACE_POINTS - 1) { assertTrue(history.update(quiet).curve.traced) }
        assertSame(PitchCurve.EMPTY, history.update(quiet).curve)
    }

    @Test
    fun `clear empties everything`() {
        val history = PitchHistory()
        repeat(40) { history.update(voiced(800.0)) }
        assertTrue(history.snapshot().window != CurveWindow.SPEECH)
        history.clear()
        val out = history.snapshot()
        assertTrue(out.curve.values.all { it.isNaN() })
        assertFalse(out.curve.traced)
        assertEquals(CurveWindow.SPEECH, out.window)
        assertNull(out.stats)
    }
}
