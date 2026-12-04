package dev.toolbox.feature.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedMathTest {

    private val second = 1_000_000_000L

    // ── 最高、平均 ──

    @Test
    fun `average is time weighted between fixes`() {
        val stats = SpeedStats()
        stats.add(0L, 2.0)
        assertNull(stats.averageMetersPerSecond)
        assertEquals(2.0, stats.maxMetersPerSecond!!, 1e-12)
        stats.add(1 * second, 4.0)
        assertEquals(3.0, stats.averageMetersPerSecond!!, 1e-12)
        stats.add(3 * second, 4.0)
        // 0–1 s 平均 3，1–3 s 平均 4：(3 + 8) / 3
        assertEquals(11.0 / 3.0, stats.averageMetersPerSecond!!, 1e-12)
        assertEquals(3.0, stats.coveredSeconds, 1e-12)
        assertEquals(4.0, stats.maxMetersPerSecond!!, 1e-12)
    }

    @Test
    fun `stopping still counts towards the average`() {
        val stats = SpeedStats()
        stats.add(0L, 10.0)
        stats.add(1 * second, 10.0)
        stats.add(2 * second, 0.0)
        stats.add(3 * second, 0.0)
        assertEquals((10.0 + 5.0 + 0.0) / 3.0, stats.averageMetersPerSecond!!, 1e-12)
    }

    @Test
    fun `gaps longer than three seconds are not counted`() {
        val stats = SpeedStats()
        stats.add(0L, 2.0)
        stats.add(1 * second, 2.0)
        stats.add(10 * second, 10.0)
        assertEquals(2.0, stats.averageMetersPerSecond!!, 1e-12)
        assertEquals(1.0, stats.coveredSeconds, 1e-12)
        assertEquals(10.0, stats.maxMetersPerSecond!!, 1e-12)
        // 断开以后从最后一条接着算
        stats.add(11 * second, 10.0)
        assertEquals((2.0 + 10.0) / 2.0, stats.averageMetersPerSecond!!, 1e-12)
    }

    @Test
    fun `time going backwards drops that interval`() {
        val stats = SpeedStats()
        stats.add(5 * second, 1.0)
        stats.add(4 * second, 3.0)
        assertNull(stats.averageMetersPerSecond)
        assertEquals(3.0, stats.maxMetersPerSecond!!, 1e-12)
    }

    @Test
    fun `invalid speeds are ignored and reset starts over`() {
        val stats = SpeedStats()
        stats.add(0L, Double.NaN)
        stats.add(0L, -1.0)
        assertNull(stats.maxMetersPerSecond)
        stats.add(0L, 1.0)
        stats.add(1 * second, 3.0)
        stats.reset()
        assertNull(stats.maxMetersPerSecond)
        assertNull(stats.averageMetersPerSecond)
        assertEquals(0.0, stats.coveredSeconds, 0.0)
    }

    // ── 单位、刻度、格式 ──

    @Test
    fun `unit conversion`() {
        assertEquals(36.0, SpeedUnit.KMH.fromMetersPerSecond(10.0), 1e-12)
        assertEquals(10.0, SpeedUnit.MS.fromMetersPerSecond(10.0), 1e-12)
        assertEquals(2.236936, SpeedUnit.MPH.fromMetersPerSecond(1.0), 1e-6)
    }

    @Test
    fun `full scale is the smallest step that fits`() {
        assertEquals(10.0, SpeedMath.fullScaleKmh(0.0), 0.0)
        assertEquals(10.0, SpeedMath.fullScaleKmh(10.0), 0.0)
        assertEquals(30.0, SpeedMath.fullScaleKmh(10.1), 0.0)
        assertEquals(240.0, SpeedMath.fullScaleKmh(130.0), 0.0)
        assertEquals(500.0, SpeedMath.fullScaleKmh(600.0), 0.0)
        assertEquals(10.0, SpeedMath.fullScaleKmh(Double.NaN), 0.0)
    }

    @Test
    fun `gauge fraction is clamped`() {
        assertEquals(0.5f, SpeedMath.fraction(60.0, 120.0), 1e-6f)
        assertEquals(1f, SpeedMath.fraction(200.0, 120.0), 0f)
        assertEquals(0f, SpeedMath.fraction(-5.0, 120.0), 0f)
        assertEquals(0f, SpeedMath.fraction(Double.NaN, 120.0), 0f)
    }

    @Test
    fun `speed formats`() {
        assertEquals("3.6", SpeedMath.format(3.6))
        assertEquals("0.0", SpeedMath.format(0.0))
        assertNull(SpeedMath.format(-1.0))
        assertEquals("10", SpeedMath.formatScale(10.0))
        assertEquals("2.8", SpeedMath.formatScale(10.0 / 3.6))
        assertEquals("6.2", SpeedMath.formatScale(SpeedUnit.MPH.fromMetersPerSecond(10.0 / 3.6)))
    }

    @Test
    fun `vertical speed has a sign except at zero`() {
        assertEquals("+0.3", SpeedMath.formatVertical(0.26))
        assertEquals("−1.5", SpeedMath.formatVertical(-1.54))
        assertEquals("0.0", SpeedMath.formatVertical(0.04))
        assertEquals("0.0", SpeedMath.formatVertical(-0.04))
        assertNull(SpeedMath.formatVertical(Double.NaN))
    }

    @Test
    fun `speed below its accuracy is likely drift`() {
        assertTrue(SpeedMath.likelyDrift(0.2, 0.5))
        assertTrue(SpeedMath.likelyDrift(0.5, 0.5))
        assertFalse(SpeedMath.likelyDrift(1.0, 0.5))
        assertFalse(SpeedMath.likelyDrift(null, 0.5))
        assertFalse(SpeedMath.likelyDrift(0.2, null))
    }

    @Test
    fun `speed stops showing after three seconds without a fix`() {
        assertEquals(0, SpeedLogic.lostSeconds(0L, 2_900_000_000L))
        assertEquals(3, SpeedLogic.lostSeconds(0L, 3 * second))
    }
}
