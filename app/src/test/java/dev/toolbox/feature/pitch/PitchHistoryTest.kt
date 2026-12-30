package dev.toolbox.feature.pitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `an old draw can finish after multiple rollovers and a clear`() {
        val history = PitchHistory()
        val held = mutableListOf<Pair<PitchCurve, FloatArray>>()
        val scratch = FloatArray(PitchHistory.TRACE_POINTS)
        repeat(3400) { i ->
            if (i == 999 || i == 1688) history.clear()
            val curve = history.update(if (i % 31 < 5) quiet else voiced(140.0 + (i % 71))).curve
            curve.copyInto(scratch)
            assertTrue(scratch.contentEquals(curve.values))
            assertEquals(scratch.last().toRawBits(), curve.lastHz.toRawBits())
            if (i % 17 == 0 || i % PitchHistory.TRACE_POINTS in setOf(0, 1, 499)) held.add(curve to scratch.copyOf())
        }
        history.clear()
        for ((curve, values) in held) {
            assertTrue(values.contentEquals(curve.values))
            curve.copyInto(scratch)
            assertTrue(values.contentEquals(scratch))
        }
    }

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

    /** 纵轴是逐帧增减着算的，和每帧把整段重新排一遍的结果对照。 */
    @Test
    fun `window matches sorting everything again`() {
        val random = Random(5)
        val history = PitchHistory()
        var window = CurveWindow.SPEECH
        repeat(8_000) { i ->
            // 一段高一段低，中间有停顿，还有一次停得比整条曲线长
            val silent = i % 97 > 80 || i in 5_000..5_600
            val center = if (i / 700 % 2 == 0) 170.0 else 700.0
            val out = history.update(if (silent) quiet else voiced(center * (0.9 + 0.2 * random.nextDouble())))

            window = CurveMath.window(out.curve.values, window)
            assertEquals("第 $i 帧", window, out.window)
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
    }
}
