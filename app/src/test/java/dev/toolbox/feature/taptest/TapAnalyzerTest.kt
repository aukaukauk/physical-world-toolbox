package dev.toolbox.feature.taptest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/** 敲击分析：合成的衰减正弦，信号从第 PRE 个采样开始，叠加 σ = 1e-4 的噪声，环境声均方 1e-8。 */
class TapAnalyzerTest {

    private val noise = 1e-8

    private fun analyze(rate: Int, seconds: Double, vararg modes: Mode, count: Int? = null): TapResult? {
        val analyzer = TapAnalyzer(rate)
        val signal = tapSignal(rate, seconds, analyzer.preSamples, modes.toList())
        return analyzer.analyze(signal, count ?: signal.size, noise)
    }

    private fun assertSingleTone(rate: Int) {
        val r = analyze(rate, 0.6, Mode(1284.0, 0.5, 0.03))
        assertNotNull(r)
        r!!
        assertEquals(1284.0, r.dominantHz, 1.5)
        assertEquals(2.303 * 0.03, r.decay20Seconds!!, 0.006)
        assertFalse(r.decayBeyondCapture)
        assertEquals(1284.0, r.centroidHz, 40.0)
        val strongest = r.peaks.maxBy { it.relativeDb }
        assertEquals(1284.0, strongest.frequencyHz, 1.5)
        assertEquals(0.0, strongest.relativeDb, 1e-9)
        assertEquals(1.0, strongest.ratioToDominant, 1e-9)
        assertFalse(r.clipped)
        assertTrue(r.snrDb > 15)
        assertEquals(TapMath.BANDS, r.bandDb.size)
        assertEquals(0f, r.bandDb[r.peakBand], 1e-4f)
        assertTrue(r.bandDb.all { it <= 0f && it >= TapMath.BAND_FLOOR_DB.toFloat() })
    }

    @Test
    fun `single decaying tone at 48 kHz gives frequency, decay and centroid`() = assertSingleTone(48_000)

    @Test
    fun `single decaying tone at 44_1 kHz gives the same`() = assertSingleTone(44_100)

    @Test
    fun `two modes both show up as peaks`() {
        val r = analyze(48_000, 0.6, Mode(800.0, 0.4, 0.05), Mode(2210.0, 0.2, 0.02))!!
        assertEquals(800.0, r.dominantHz, 3.0)
        assertTrue("谱峰 ${r.peaks}", r.peaks.size >= 2)
        val low = r.peaks.minBy { abs(it.frequencyHz - 800.0) }
        val high = r.peaks.minBy { abs(it.frequencyHz - 2210.0) }
        assertEquals(800.0, low.frequencyHz, 3.0)
        assertEquals(2210.0, high.frequencyHz, 3.0)
        assertEquals(2.7625, high.ratioToDominant, 0.01)
        assertTrue(high.relativeDb < 0)
        // 按频率从低到高
        assertEquals(r.peaks.sortedBy { it.frequencyHz }, r.peaks)
    }

    @Test
    fun `a tap barely above the noise is not a tap`() {
        assertNull(analyze(48_000, 0.6, Mode(1284.0, 3e-4, 0.03)))
    }

    @Test
    fun `clipping is flagged and the reading is still given`() {
        val r = analyze(48_000, 0.6, Mode(1284.0, 1.2, 0.03))
        assertNotNull(r)
        assertTrue(r!!.clipped)
        assertEquals(1284.0, r.dominantHz, 3.0)
    }

    @Test
    fun `decay longer than the capture is reported as beyond`() {
        val r = analyze(48_000, 1.5, Mode(1284.0, 0.5, 2.0))!!
        assertNull(r.decay20Seconds)
        assertTrue(r.decayBeyondCapture)
    }

    @Test
    fun `not enough dynamic range gives no decay and not beyond`() {
        // 最响处比环境声只高约 20 dB：够算一下敲击，不够量余音
        val r = analyze(48_000, 0.6, Mode(1284.0, 2e-3, 0.03))!!
        assertNull(r.decay20Seconds)
        assertFalse(r.decayBeyondCapture)
    }

    @Test
    fun `a short capture does not crash and still finds the frequency`() {
        val r = analyze(48_000, 0.6, Mode(1284.0, 0.5, 0.03), count = 6000)!!
        assertEquals(1284.0, r.dominantHz, 6.0)
    }

    @Test
    fun `the strongest peak is the dominant one`() {
        val r = analyze(48_000, 0.6, Mode(900.0, 0.1, 0.04), Mode(3100.0, 0.4, 0.04))!!
        assertEquals(3100.0, r.dominantHz, 3.0)
        val p = r.peaks.single { it.relativeDb == 0.0 }
        assertEquals(3100.0, p.frequencyHz, 3.0)
        val low = r.peaks.minBy { abs(it.frequencyHz - 900.0) }
        assertEquals(900.0 / 3100.0, low.ratioToDominant, 0.01)
    }

    @Test
    fun `the same short tap a little lighter in background noise compares as similar`() {
        // 白噪声 σ = 1e-3；400 Hz、τ = 15 ms 的一下，比环境声高约 28 dB，另一下轻 5 dB（约 23 dB）
        val rate = 48_000
        val sigma = 1e-3
        fun tap(amplitude: Double, seed: Int): TapResult {
            val analyzer = TapAnalyzer(rate)
            val signal = tapSignal(rate, 0.6, analyzer.preSamples, listOf(Mode(400.0, amplitude, 0.015)), sigma, seed)
            return analyzer.analyze(signal, signal.size, sigma * sigma)!!
        }
        val loud = tap(0.05, seed = 1)
        val light = tap(0.05 * 10.0.pow(-5.0 / 20), seed = 2)
        for ((reference, current) in listOf(loud to light, light to loud)) {
            val c = TapMath.compare(reference, current)
            assertTrue("谱重心之比 ${c.centroidRatio}", abs(c.centroidRatio - 1) < 0.1)
            assertFalse(c.forceWarning)
            assertEquals(TapVerdict.SIMILAR, c.verdict)
        }
    }

    @Test
    fun `an empty capture gives nothing`() {
        assertNull(TapAnalyzer(48_000).analyze(FloatArray(10), 10, noise))
        assertNull(TapAnalyzer(48_000).analyze(FloatArray(48_000), 48_000, noise))
    }
}
