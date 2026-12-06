package dev.toolbox.feature.carperf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `a stop between the two fixes after the onset is not pushed back to twice the distance`() {
        // 50 km/h 以 9.5 m/s² 刹停用 1.46 s：三次定位依次是 13.89、4.39、0
        val v0 = 50.0 / 3.6
        val r = BrakeMath.analyze(brake(v0, 9.5, 0.0))
        assertNotNull(r)
        assertEquals(v0 * v0 / 19.0, r!!.distance, 0.5)
        assertEquals(9.5 / PerfMath.STANDARD_G, r.meanDecelG, 0.05)
    }

    @Test
    fun `short hard stops overshoot by at most a few metres whatever the fix phase`() {
        for (kmh in listOf(30.0, 36.0, 40.0, 45.0, 50.0, 55.0, 60.0)) {
            for (decel in listOf(8.0, 9.5)) {
                val v0 = kmh / 3.6
                val truth = v0 * v0 / (2 * decel)
                for (i in 0 until 20) {
                    val label = "$kmh km/h、$decel m/s²、相位 ${i / 20.0}"
                    val r = BrakeMath.analyze(brake(v0, decel, i / 20.0))
                    assertNotNull(label, r)
                    // 1 Hz 的定位只跟上一两次下降时距离只会多算；以前最多会多算到将近一倍
                    assertTrue("$label：${r!!.distance} 对 $truth", r.distance - truth in -0.5..5.0)
                }
            }
        }
    }

    @Test
    fun `stops of two seconds or longer do not overshoot whatever the fix phase`() {
        // 刹停两秒以上时，踩下之后至少有两次定位车还没停，下降率就是真的减速度，起点推得准；
        // 不到两秒（哪怕一秒半以上）时下降率量小了，仍会多算两三米，所以说明文字的分界是两秒
        for (kmh in 30..130 step 5) {
            for (decel in listOf(6.0, 7.0, 8.0, 9.5, 11.0)) {
                val v0 = kmh / 3.6
                if (v0 / decel < 2.0) continue
                val truth = v0 * v0 / (2 * decel)
                for (i in 0 until 20) {
                    val label = "$kmh km/h、$decel m/s²、相位 ${i / 20.0}"
                    val r = BrakeMath.analyze(brake(v0, decel, i / 20.0))
                    assertNotNull(label, r)
                    assertTrue("$label：${r!!.distance} 对 $truth", r.distance - truth in -0.5..0.5)
                }
            }
        }
    }

    @Test
    fun `one drop straight to a stop is still a brake`() {
        // 30 km/h 以 9.5 m/s² 不到 0.9 s 就停了：刚过一次定位就踩，下一次定位已经是 0
        val v0 = 30.5 / 3.6
        val fixes = brake(v0, 9.5, 0.95)
        val r = BrakeMath.analyze(fixes)
        assertNotNull(r)
        assertEquals(v0, r!!.initialSpeed, 1e-9)
        assertEquals(v0 * v0 / 19.0, r.distance, 1.0)
    }

    @Test
    fun `fix quality follows the accuracy around the onset`() {
        assertEquals(FixQuality.POOR, BrakeMath.analyze(brake(30.0, 9.0, 0.4, accuracy = 2.0))!!.quality)
        assertEquals(FixQuality.UNKNOWN, BrakeMath.analyze(brake(30.0, 9.0, 0.4, accuracy = null))!!.quality)
    }
}
