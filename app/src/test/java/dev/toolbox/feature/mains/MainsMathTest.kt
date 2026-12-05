package dev.toolbox.feature.mains

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class MainsMathTest {

    /** 基带序列 exp(j·2π·δ·k/R) 加标准差 [sigma] 的复高斯噪声。 */
    private fun baseband(deltaHz: Double, count: Int, rate: Double = 25.0, sigma: Double = 0.01, amplitude: Double = 1.0, seed: Int = 3): Pair<DoubleArray, DoubleArray> {
        val r = Random(seed)
        val re = DoubleArray(count) { k -> amplitude * cos(2 * PI * deltaHz * k / rate) + MainsSignals.gaussian(r) * sigma }
        val im = DoubleArray(count) { k -> amplitude * sin(2 * PI * deltaHz * k / rate) + MainsSignals.gaussian(r) * sigma }
        return re to im
    }

    // ---- zoomPeak ----

    @Test
    fun `zoom peak reads the offset of a sixteen second baseband tone to half a millihertz`() {
        val (re, im) = baseband(-0.026, 400)
        val line = MainsMath.zoomPeak(re, im, 400, multiplier = 2, nominalHz = 50)
        assertNotNull(line)
        assertEquals(2, line!!.multiplier)
        assertEquals(49.987, line.mainsHz, 0.0005)
        assertTrue(line.snrDb > 30)
    }

    @Test
    fun `zoom peak works on four seconds with a coarser result`() {
        val (re, im) = baseband(-0.026, 100)
        val line = MainsMath.zoomPeak(re, im, 100, multiplier = 2, nominalHz = 50)
        assertNotNull(line)
        assertEquals(49.987, line!!.mainsHz, 0.005)
    }

    @Test
    fun `zoom peak at 60 Hz uses the 30 Hz baseband rate`() {
        // 第 3 条、电网 60.02 Hz：基带偏 3 × 0.02 = 0.06 Hz
        val (re, im) = baseband(0.06, 480, rate = 30.0)
        val line = MainsMath.zoomPeak(re, im, 480, multiplier = 3, nominalHz = 60)
        assertEquals(60.02, line!!.mainsHz, 0.0005)
    }

    @Test
    fun `a tone outside the search range gives no line`() {
        // 第 2 条只在基带 ±1 Hz 里找
        val (re, im) = baseband(1.5, 400)
        assertNull(MainsMath.zoomPeak(re, im, 400, multiplier = 2, nominalHz = 50))
    }

    @Test
    fun `noise alone gives no line`() {
        for (seed in 1..5) {
            val (re, im) = baseband(0.0, 400, amplitude = 0.0, sigma = 1.0, seed = seed)
            for (m in 1..MainsMath.HARMONICS) {
                assertNull("种子 $seed 第 $m 条", MainsMath.zoomPeak(re, im, 400, multiplier = m, nominalHz = 50))
            }
        }
    }

    @Test
    fun `too few points gives no line`() {
        val (re, im) = baseband(0.0, 8)
        assertNull(MainsMath.zoomPeak(re, im, 8, multiplier = 2, nominalHz = 50))
    }

    // ---- combine ----

    private fun line(m: Int, hz: Double, snr: Double = 25.0) = HarmonicLine(m, hz, snr)

    @Test
    fun `two agreeing lines give a good reading between them`() {
        val outcome = MainsMath.combine(listOf(line(2, 49.987), line(4, 49.989)), 50, seconds = 16)
        val e = (outcome as MainsOutcome.Reading).estimate
        assertEquals(MainsQuality.GOOD, e.quality)
        assertTrue(e.mainsHz > 49.987 && e.mainsHz < 49.989)
        // 倍数高的权重大
        assertTrue(e.mainsHz > 49.988)
        assertEquals(listOf(2, 4), e.multipliers)
        assertEquals(3, e.decimals)
    }

    @Test
    fun `a single line is a two decimal reading`() {
        val e = (MainsMath.combine(listOf(line(2, 49.99)), 50, seconds = 16) as MainsOutcome.Reading).estimate
        assertEquals(MainsQuality.SINGLE, e.quality)
        assertEquals(2, e.decimals)
        assertEquals(49.99, e.mainsHz, 0.0)
    }

    @Test
    fun `300 Hz alone is ambiguous for either nominal`() {
        assertEquals(MainsOutcome.Ambiguous, MainsMath.combine(listOf(line(6, 50.01)), 50, seconds = 16))
        assertEquals(MainsOutcome.Ambiguous, MainsMath.combine(listOf(line(5, 60.012)), 60, seconds = 16))
        // 别的单条照常给数
        assertTrue(MainsMath.combine(listOf(line(5, 50.01)), 50, seconds = 16) is MainsOutcome.Reading)
    }

    @Test
    fun `300 Hz backed by another line is good`() {
        val e = (MainsMath.combine(listOf(line(6, 50.01), line(2, 50.012)), 50, seconds = 16) as MainsOutcome.Reading).estimate
        assertEquals(MainsQuality.GOOD, e.quality)
        assertEquals(listOf(2, 6), e.multipliers)
    }

    @Test
    fun `lines that disagree give a conflict`() {
        assertEquals(MainsOutcome.Conflict, MainsMath.combine(listOf(line(2, 49.90), line(4, 50.05)), 50, seconds = 16))
    }

    @Test
    fun `no lines gives none`() {
        assertEquals(MainsOutcome.None, MainsMath.combine(emptyList(), 50, seconds = 16))
    }

    @Test
    fun `the agreeing pair wins over a stronger outlier`() {
        val outcome = MainsMath.combine(
            listOf(line(2, 49.987, 20.0), line(3, 49.988, 20.0), line(8, 49.70, 40.0)),
            50,
            seconds = 16,
        )
        val e = (outcome as MainsOutcome.Reading).estimate
        assertEquals(listOf(2, 3), e.multipliers)
        assertEquals(49.9875, e.mainsHz, 0.001)
    }

    @Test
    fun `three decimals need enough time and a strong enough line`() {
        val pair = listOf(line(2, 49.987), line(4, 49.988))
        assertEquals(2, (MainsMath.combine(pair, 50, seconds = 8) as MainsOutcome.Reading).estimate.decimals)
        assertEquals(3, (MainsMath.combine(pair, 50, seconds = 12) as MainsOutcome.Reading).estimate.decimals)
        val weak = listOf(line(2, 49.987, 18.0), line(4, 49.988, 19.0))
        assertEquals(2, (MainsMath.combine(weak, 50, seconds = 16) as MainsOutcome.Reading).estimate.decimals)
    }

    // ---- 曲线统计、刻度、格式化 ----

    @Test
    fun `swing is max minus min over the last minute ignoring breaks`() {
        val points = buildList {
            add(MainsPoint(0, 49.0)) // 一分钟以前，不算
            for (i in 0 until 12) add(MainsPoint(10_000L + i * 5_000L, 50.0 + i * 0.001))
            add(MainsPoint(70_000L, Double.NaN))
        }
        assertEquals(0.011, MainsMath.swing(points)!!, 1e-9)
    }

    @Test
    fun `swing needs ten readings`() {
        val points = List(9) { MainsPoint(it * 1_000L, 50.0) } + MainsPoint(9_000L, Double.NaN)
        assertNull(MainsMath.swing(points))
        assertNull(MainsMath.swing(emptyList()))
    }

    @Test
    fun `scale maps nominal plus minus a quarter hertz to the whole bar`() {
        assertEquals(0.5f, MainsMath.scalePosition(50.0, 50), 1e-6f)
        assertEquals(0.1f, MainsMath.scalePosition(49.8, 50), 1e-6f)
        assertEquals(0.9f, MainsMath.scalePosition(60.2, 60), 1e-6f)
    }

    @Test
    fun `deviation is whole signed millihertz`() {
        assertEquals("+12", MainsMath.formatDeviation(0.0123))
        assertEquals("0", MainsMath.formatDeviation(-0.0004))
        assertEquals("−2", MainsMath.formatDeviation(-0.0016))
    }

    @Test
    fun `reading uses the estimate's decimals`() {
        assertEquals("49.987", MainsMath.formatHz(MainsEstimate(49.9871, MainsQuality.GOOD, listOf(2, 4), 30.0, 3)))
        assertEquals("49.99", MainsMath.formatHz(MainsEstimate(49.9871, MainsQuality.SINGLE, listOf(2), 30.0, 2)))
    }

    @Test
    fun `other formats`() {
        assertEquals("11", MainsMath.formatMilliHz(0.0112))
        assertEquals("27", MainsMath.formatDb(26.6))
        assertEquals("100、200、300", MainsMath.harmonicList(listOf(2, 4, 6), 50, "、"))
    }
}
