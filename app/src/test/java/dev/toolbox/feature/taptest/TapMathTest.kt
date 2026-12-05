package dev.toolbox.feature.taptest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** 比较和格式化。比较用的结果由真的分析器从合成信号算出来。 */
class TapMathTest {

    private fun tap(hz: Double, tau: Double, amplitude: Double = 0.3, seed: Int = 11): TapResult {
        val analyzer = TapAnalyzer(48_000)
        val signal = tapSignal(48_000, 0.6, analyzer.preSamples, listOf(Mode(hz, amplitude, tau)), seed = seed)
        return analyzer.analyze(signal, signal.size, 1e-8)!!
    }

    private fun result(
        centroid: Double = 1000.0,
        decay: Double? = 0.05,
        peakDbfs: Double = -20.0,
        bands: FloatArray = FloatArray(TapMath.BANDS) { -it.toFloat() },
    ) = TapResult(
        dominantHz = centroid,
        peaks = emptyList(),
        centroidHz = centroid,
        bandDb = bands,
        peakBand = 0,
        decay20Seconds = decay,
        decayBeyondCapture = false,
        peakDbfs = peakDbfs,
        snrDb = 40.0,
        clipped = false,
    )

    @Test
    fun `a tap compared with itself is similar`() {
        val r = tap(1284.0, 0.03)
        val c = TapMath.compare(r, r)
        assertTrue(c.similarity >= 0.99)
        assertEquals(TapVerdict.SIMILAR, c.verdict)
        assertEquals(1.0, c.centroidRatio, 1e-12)
        assertEquals(1.0, c.decayRatio!!, 1e-12)
        assertEquals(0.0, c.forceDeltaDb, 1e-12)
        assertFalse(c.forceWarning)
    }

    @Test
    fun `the same tap with fresh noise is still similar`() {
        val c = TapMath.compare(tap(1284.0, 0.03, seed = 1), tap(1284.0, 0.03, seed = 2))
        assertEquals(TapVerdict.SIMILAR, c.verdict)
    }

    @Test
    fun `lower and longer than the reference reads as duller and longer`() {
        val c = TapMath.compare(tap(1284.0, 0.03), tap(700.0, 0.06))
        assertEquals(700.0 / 1284.0, c.centroidRatio, 0.03)
        assertEquals(2.0, c.decayRatio!!, 0.15)
        assertEquals(700.0 / 1284.0, c.dominantRatio, 0.01)
        assertEquals(TapVerdict.DULLER_LONGER, c.verdict)
    }

    @Test
    fun `higher and shorter than the reference reads as brighter`() {
        val c = TapMath.compare(tap(700.0, 0.06), tap(1284.0, 0.03))
        assertEquals(TapVerdict.BRIGHTER, c.verdict)
    }

    @Test
    fun `ten dB louder shows as force delta with a warning`() {
        val c = TapMath.compare(tap(1284.0, 0.03, amplitude = 0.1), tap(1284.0, 0.03, amplitude = 0.1 * 10.0.pow(0.5)))
        assertEquals(10.0, c.forceDeltaDb, 1.0)
        assertTrue(c.forceWarning)
        assertEquals(TapVerdict.SIMILAR, c.verdict)
        assertFalse(TapMath.compare(result(peakDbfs = -20.0), result(peakDbfs = -25.0)).forceWarning)
        assertTrue(TapMath.compare(result(peakDbfs = -20.0), result(peakDbfs = -27.0)).forceWarning)
    }

    @Test
    fun `a missing decay on either side skips decay rules`() {
        val ref = result(centroid = 1000.0, decay = null)
        val cur = result(centroid = 1000.0, decay = 0.5)
        val c = TapMath.compare(ref, cur)
        assertNull(c.decayRatio)
        assertEquals(TapVerdict.SIMILAR, c.verdict)
        val d = TapMath.compare(result(decay = 0.05), result(decay = null, bands = FloatArray(TapMath.BANDS) { (it % 3).toFloat() }))
        assertNull(d.decayRatio)
        assertNotEquals(TapVerdict.LONGER, d.verdict)
        assertNotEquals(TapVerdict.SHORTER, d.verdict)
        assertEquals(TapVerdict.DIFFERENT, d.verdict)
    }

    @Test
    fun `verdict order follows the rules`() {
        assertEquals(TapVerdict.SIMILAR, TapMath.verdict(1.05, 1.1, 0.9))
        assertEquals(TapVerdict.DULLER_LONGER, TapMath.verdict(0.8, 1.5, 0.9))
        assertEquals(TapVerdict.DULLER, TapMath.verdict(0.8, 1.0, 0.9))
        assertEquals(TapVerdict.DULLER, TapMath.verdict(0.8, null, 0.9))
        assertEquals(TapVerdict.LONGER, TapMath.verdict(1.0, 1.5, 0.5))
        assertEquals(TapVerdict.BRIGHTER, TapMath.verdict(1.3, 1.0, 0.9))
        assertEquals(TapVerdict.SHORTER, TapMath.verdict(1.0, 0.5, 0.9))
        assertEquals(TapVerdict.DIFFERENT, TapMath.verdict(1.0, 1.0, 0.5))
        // 相似度够，但余音差太多，不算「差不多」
        assertEquals(TapVerdict.LONGER, TapMath.verdict(1.0, 1.45, 0.95))
    }

    @Test
    fun `correlation handles flat and opposite curves`() {
        val up = FloatArray(10) { it.toFloat() }
        val down = FloatArray(10) { -it.toFloat() }
        val flat = FloatArray(10) { -3f }
        assertEquals(1.0, TapMath.correlation(up, up), 1e-9)
        assertEquals(-1.0, TapMath.correlation(up, down), 1e-9)
        assertEquals(1.0, TapMath.correlation(flat, flat), 1e-9)
        assertEquals(0.0, TapMath.correlation(flat, up), 1e-9)
        // 负相关在比较里当 0
        assertEquals(0.0, TapMath.compare(result(bands = up), result(bands = down)).similarity, 1e-9)
    }

    @Test
    fun `formatting`() {
        assertEquals("1284", TapMath.formatHz(1283.6))
        assertEquals("60", TapMath.formatHz(60.2))
        assertEquals("69", TapMath.formatDecayMs(0.0691))
        assertEquals("1500", TapMath.formatDecayMs(1.7))
        assertEquals("87", TapMath.formatPercent(0.874))
        assertEquals("100", TapMath.formatPercent(1.0))
        assertEquals("0", TapMath.formatPercent(-0.2))
        assertEquals("0", TapMath.formatRelativeDb(0.0))
        assertEquals("0", TapMath.formatRelativeDb(-0.3))
        assertEquals("−12", TapMath.formatRelativeDb(-12.4))
        assertEquals("1.00", TapMath.formatRatio(1.0))
        assertEquals("2.76", TapMath.formatRatio(2.7625))
        assertEquals(10, TapMath.forceMagnitudeDb(-9.6))
        assertEquals(1f, TapMath.barFraction(0f), 1e-6f)
        assertEquals(0f, TapMath.barFraction(-50f), 1e-6f)
        assertEquals(0f, TapMath.barFraction(-80f), 1e-6f)
        assertEquals(0.5f, TapMath.barFraction(-25f), 1e-6f)
    }
}
