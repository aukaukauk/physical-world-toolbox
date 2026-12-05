package dev.toolbox.feature.bounce

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** 弹跳球的公式：理想序列、只有两次落地、开头杂音、漏听截断、时刻抖动、格式化。 */
class BounceMathTest {

    /** 从 [dropMeters] 静止落下、恢复系数 [e] 的球的落地时刻，从 [start] 起，共 [impacts] 次。 */
    private fun ideal(e: Double, dropMeters: Double, impacts: Int, start: Double = 0.0): DoubleArray {
        var flight = 2 * e * sqrt(2 * BounceMath.G * dropMeters) / BounceMath.G
        var t = start
        return DoubleArray(impacts) { i ->
            if (i > 0) {
                t += flight
                flight *= e
            }
            t
        }
    }

    @Test
    fun `ideal sequence gives restitution, first apex and drop height`() {
        val r = BounceMath.analyze(ideal(0.8, 1.0, 6))!!
        assertEquals(0.8, r.restitution!!, 1e-9)
        assertEquals(0.64, r.firstApexMeters, 1e-9)
        assertEquals(1.0, r.dropHeightMeters!!, 1e-9)
        assertEquals(0.64, r.energyKept!!, 1e-9)
        assertEquals(5, r.bounces.size)
        assertEquals(6, r.impactCount)
        assertNull(r.bounces[0].restitution)
        r.bounces.drop(1).forEach { assertEquals(0.8, it.restitution!!, 1e-9) }
        assertFalse(r.droppedLeading)
        assertFalse(r.truncated)
    }

    @Test
    fun `bounce apex follows g t squared over 8`() {
        assertEquals(BounceMath.G * 0.25 / 8, BounceMath.apexMeters(0.5), 1e-12)
        val r = BounceMath.analyze(ideal(0.7, 0.5, 5))!!
        r.bounces.forEach { assertEquals(BounceMath.G * it.flightSeconds * it.flightSeconds / 8, it.apexMeters, 1e-12) }
    }

    @Test
    fun `two impacts give only the first apex`() {
        val t = 0.6
        val r = BounceMath.analyze(doubleArrayOf(1.0, 1.0 + t))!!
        assertNull(r.restitution)
        assertNull(r.dropHeightMeters)
        assertNull(r.energyKept)
        assertEquals(BounceMath.G * t * t / 8, r.firstApexMeters, 1e-12)
        assertEquals(2, r.impactCount)
    }

    @Test
    fun `fewer than two impacts give no result`() {
        assertNull(BounceMath.analyze(doubleArrayOf()))
        assertNull(BounceMath.analyze(doubleArrayOf(0.3)))
    }

    @Test
    fun `a leading noise out of rhythm is dropped`() {
        val base = ideal(0.8, 1.0, 6, start = 1.0)
        val first = base[1] - base[0]
        val withNoise = doubleArrayOf(base[0] - 1.6 * first) + base
        val r = BounceMath.analyze(withNoise)!!
        val clean = BounceMath.analyze(base)!!
        assertTrue(r.droppedLeading)
        assertEquals(clean.restitution!!, r.restitution!!, 1e-9)
        assertEquals(clean.firstApexMeters, r.firstApexMeters, 1e-9)
        assertEquals(clean.dropHeightMeters!!, r.dropHeightMeters!!, 1e-9)
        assertEquals(clean.bounces.size, r.bounces.size)
    }

    @Test
    fun `a leading impact in rhythm is kept`() {
        val base = ideal(0.8, 1.0, 6, start = 1.0)
        val first = base[1] - base[0]
        val withEarlier = doubleArrayOf(base[0] - 1.25 * first) + base
        val r = BounceMath.analyze(withEarlier)!!
        assertFalse(r.droppedLeading)
        assertEquals(6, r.bounces.size)
        assertEquals(0.8, r.restitution!!, 1e-9)
    }

    @Test
    fun `a missed impact of a dull ball truncates the sequence`() {
        val full = ideal(0.55, 1.0, 8)
        val missed = full.filterIndexed { i, _ -> i != 4 }.toDoubleArray()
        val r = BounceMath.analyze(missed)!!
        assertTrue(r.truncated)
        assertEquals(3, r.bounces.size)
        assertEquals(0.55, r.restitution!!, 0.001)
    }

    @Test
    fun `half a millisecond of jitter keeps restitution and drop height close`() {
        val clean = ideal(0.8, 1.0, 8)
        val jitter = doubleArrayOf(0.0005, -0.0005, 0.0003, -0.0002, 0.0005, -0.0004, 0.0001, -0.0005)
        val noisy = DoubleArray(clean.size) { clean[it] + jitter[it] }
        val r = BounceMath.analyze(noisy)!!
        assertFalse(r.truncated)
        assertFalse(r.droppedLeading)
        assertEquals(0.8, r.restitution!!, 0.01)
        assertTrue("下落高度 ${r.dropHeightMeters}", abs(r.dropHeightMeters!! - 1.0) < 0.03)
    }

    @Test
    fun `out of order times give no result`() {
        assertNull(BounceMath.analyze(doubleArrayOf(1.0, 0.5, 0.8)))
    }

    @Test
    fun `formatting`() {
        assertEquals("83.4", BounceMath.formatHeight(0.834))
        assertEquals("152", BounceMath.formatHeight(1.523))
        assertEquals("99.9", BounceMath.formatHeight(0.9994))
        assertEquals("100", BounceMath.formatHeight(0.9996))
        assertEquals("0.82", BounceMath.formatRestitution(0.8163))
        assertEquals("0.555", BounceMath.formatFlight(0.5551))
        assertEquals("64", BounceMath.formatPercent(0.6401))
    }

    @Test
    fun `median of odd and even counts`() {
        assertEquals(2.0, BounceMath.median(doubleArrayOf(3.0, 1.0, 2.0)), 0.0)
        assertEquals(2.5, BounceMath.median(doubleArrayOf(4.0, 1.0, 2.0, 3.0)), 0.0)
    }
}
