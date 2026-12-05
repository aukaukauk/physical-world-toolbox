package dev.toolbox.feature.carperf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BrakeMathTest {

    /**
     * 从 [v0] 以 [decel] 刹到停（t = 0 踩刹车），每秒一次定位，定位时刻是 `phase + n`；
     * 定位报的是 [delay] 秒之前的速度（芯片的滤波延迟）。
     */
    private fun brake(
        v0: Double,
        decel: Double,
        phase: Double,
        delay: Double = 0.0,
        accuracy: Double? = 0.3,
    ): List<SpeedFix> = (-6..12).map { n ->
        val t = phase + n
        val tt = t - delay
        val v = if (tt <= 0) v0 else maxOf(0.0, v0 - decel * tt)
        SpeedFix((t * 1e9).toLong() + 100_000_000_000L, v, accuracy)
    }

    @Test
    fun `distance does not depend on the fix phase`() {
        for (phase in listOf(0.0, 0.4, 0.7, 0.9)) {
            val r = BrakeMath.analyze(brake(30.0, 9.0, phase))
            assertNotNull("phase $phase", r)
            assertEquals("phase $phase", 50.0, r!!.distance, 0.3)
            assertEquals("phase $phase", 42.87, r.distanceFrom100!!, 0.3)
            assertEquals("phase $phase", 30.0, r.initialSpeed, 1e-9)
            assertEquals("phase $phase", 9.0 / PerfMath.STANDARD_G, r.meanDecelG, 0.01)
            assertEquals(FixQuality.GOOD, r.quality)
        }
    }

    @Test
    fun `a uniform fix delay leaves the distance unchanged`() {
        for (phase in listOf(0.0, 0.4, 0.7)) {
            val plain = BrakeMath.analyze(brake(30.0, 9.0, phase))!!
            val late = BrakeMath.analyze(brake(30.0, 9.0, phase, delay = 0.5))!!
            assertEquals(plain.distance, late.distance, 0.05)
            assertEquals(plain.distanceFrom100!!, late.distanceFrom100!!, 0.05)
        }
    }

    @Test
    fun `below 100 there is no 100 to 0 but a folded value`() {
        val r = BrakeMath.analyze(brake(22.0, 8.0, 0.3))!!
        assertNull(r.distanceFrom100)
        assertEquals(22.0 * 22.0 / 16.0, r.distance, 0.3)
        val ratio = PerfMath.SPEED_100 / 22.0
        assertEquals(r.distance * ratio * ratio, r.folded100, 1e-9)
    }

    @Test
    fun `speed coming back up before the stop is not a result`() {
        val fixes = listOf(30.0, 30.0, 30.0, 21.0, 12.0, 13.0, 4.0, 0.0).mapIndexed { i, v ->
            SpeedFix(i * 1_000_000_000L, v, 0.3)
        }
        assertNull(BrakeMath.analyze(fixes))
    }

    @Test
    fun `no stop means no result`() {
        val fixes = listOf(30.0, 30.0, 30.0, 21.0, 12.0, 6.0, 3.0).mapIndexed { i, v ->
            SpeedFix(i * 1_000_000_000L, v, 0.3)
        }
        assertNull(BrakeMath.analyze(fixes))
    }

    @Test
    fun `a gap between fixes is not a result`() {
        val fixes = listOf(0L to 30.0, 1L to 30.0, 2L to 21.0, 3L to 12.0, 7L to 0.0).map { (s, v) ->
            SpeedFix(s * 1_000_000_000L, v, 0.3)
        }
        assertNull(BrakeMath.analyze(fixes))
    }

    @Test
    fun `onset needs two clear drops in a row`() {
        val one = listOf(30.0, 28.5, 28.2, 28.0).mapIndexed { i, v -> SpeedFix(i * 1_000_000_000L, v) }
        assertNull(BrakeMath.onsetIndex(one))
        val two = listOf(30.0, 30.0, 27.0, 24.0).mapIndexed { i, v -> SpeedFix(i * 1_000_000_000L, v) }
        assertEquals(2, BrakeMath.onsetIndex(two))
    }

    @Test
    fun `fix quality follows the accuracy around the onset`() {
        assertEquals(FixQuality.POOR, BrakeMath.analyze(brake(30.0, 9.0, 0.4, accuracy = 2.0))!!.quality)
        assertEquals(FixQuality.UNKNOWN, BrakeMath.analyze(brake(30.0, 9.0, 0.4, accuracy = null))!!.quality)
    }
}
