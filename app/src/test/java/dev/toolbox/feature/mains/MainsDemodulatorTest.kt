package dev.toolbox.feature.mains

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.log10

class MainsDemodulatorTest {

    /** 喂 [seconds] 秒的 [hz] 正弦（无噪声），每帧 [frame] 个采样。 */
    private fun feed(d: MainsDemodulator, hz: Double, seconds: Double, frame: Int) {
        val source = MainsSignals.Source(d.sampleRateHz, listOf(MainsSignals.Part(0, 0.1, hz)), sigma = 0.0, mainsHz = { 0.0 })
        val frames = (seconds * d.sampleRateHz / frame).toInt()
        repeat(frames) { d.process(source.next(frame)) }
    }

    private class Baseband(val re: DoubleArray, val im: DoubleArray, val n: Int) {
        fun magnitude(i: Int) = hypot(re[i], im[i])

        /** 第 i+1 个点相对第 i 个点转了多少弧度（−π..π）。 */
        fun phaseStep(i: Int): Double {
            val r = re[i + 1] * re[i] + im[i + 1] * im[i]
            val q = im[i + 1] * re[i] - re[i + 1] * im[i]
            return atan2(q, r)
        }

        fun meanMagnitude() = (0 until n).sumOf(::magnitude) / n
    }

    private fun baseband(d: MainsDemodulator, multiplier: Int): Baseband {
        val re = DoubleArray(d.capacity)
        val im = DoubleArray(d.capacity)
        val n = d.copyLatest(multiplier, d.capacity, re, im)
        return Baseband(re, im, n)
    }

    private fun assertPhaseSteps(b: Baseband, expected: Double) {
        assertTrue("基带点太少：${b.n}", b.n >= 10)
        for (i in 0 until b.n - 1) assertEquals("第 $i 步", expected, b.phaseStep(i), 1e-3)
    }

    @Test
    fun `second harmonic turns at the offset frequency and keeps its magnitude`() {
        val d = MainsDemodulator(48_000, 50)
        assertEquals(1920, d.hop)
        assertEquals(7680, d.windowSize)
        feed(d, 100.3, 2.0, frame = 960)
        val b2 = baseband(d, 2)
        assertPhaseSteps(b2, 2 * PI * 0.3 / 25)
        val mean = b2.meanMagnitude()
        for (i in 0 until b2.n) assertEquals(mean, b2.magnitude(i), mean * 1e-3)
        for (m in listOf(1, 4)) {
            val other = baseband(d, m).meanMagnitude()
            assertTrue("第 $m 条只低了 ${20 * log10(mean / other)} dB", 20 * log10(mean / other) > 40)
        }
    }

    @Test
    fun `odd harmonics need no phase correction either`() {
        val d = MainsDemodulator(48_000, 50)
        feed(d, 150.3, 2.0, frame = 960)
        assertPhaseSteps(baseband(d, 3), 2 * PI * 0.3 / 25)
    }

    @Test
    fun `works at 44_1 kHz and 60 Hz with frames that do not line up with hops`() {
        val d = MainsDemodulator(44_100, 60)
        assertEquals(1470, d.hop)
        feed(d, 120.3, 2.0, frame = 882)
        assertPhaseSteps(baseband(d, 2), 2 * PI * 0.3 / 30)
    }

    @Test
    fun `first point after four hops and then one per hop`() {
        val d = MainsDemodulator(48_000, 50)
        assertEquals(0, d.process(FloatArray(d.windowSize - 1)))
        assertEquals(1, d.process(FloatArray(1)))
        assertEquals(2, d.process(FloatArray(2 * d.hop)))
        assertEquals(3, d.count)
    }

    @Test
    fun `keeps at most sixteen seconds of points and reset empties them`() {
        val d = MainsDemodulator(48_000, 50)
        assertEquals(400, d.capacity)
        feed(d, 100.0, 20.0, frame = 960)
        assertEquals(400, d.count)
        d.reset()
        assertEquals(0, d.count)
        val re = DoubleArray(10)
        val im = DoubleArray(10)
        assertEquals(0, d.copyLatest(2, 10, re, im))
        // 清空后要重新攒满一个窗才出点
        assertEquals(0, d.process(FloatArray(d.windowSize - 1)))
    }

    @Test
    fun `copyLatest returns the newest points oldest first`() {
        val d = MainsDemodulator(48_000, 50)
        feed(d, 100.3, 20.0, frame = 960)
        val all = baseband(d, 2)
        val re = DoubleArray(5)
        val im = DoubleArray(5)
        assertEquals(5, d.copyLatest(2, 5, re, im))
        for (i in 0 until 5) {
            assertEquals(all.re[all.n - 5 + i], re[i], 0.0)
            assertEquals(all.im[all.n - 5 + i], im[i], 0.0)
        }
    }

    @Test
    fun `only whole-sample hops are supported`() {
        assertTrue(MainsDemodulator.supports(48_000, 50))
        assertTrue(MainsDemodulator.supports(48_000, 60))
        assertTrue(MainsDemodulator.supports(44_100, 50))
        assertTrue(MainsDemodulator.supports(44_100, 60))
        assertFalse(MainsDemodulator.supports(16_000, 60))
        assertFalse(MainsDemodulator.supports(0, 50))
    }
}
