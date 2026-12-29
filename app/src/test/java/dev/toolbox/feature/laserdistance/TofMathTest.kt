package dev.toolbox.feature.laserdistance

import dev.toolbox.core.catalog.TofHold
import dev.toolbox.core.catalog.TofSample
import dev.toolbox.core.catalog.TofValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TofMathTest {
    // 真机读数的前六个数
    private val near = floatArrayOf(75f, 0f, 73.25f, 76.75f, 19.618f, 0.625f)
    private val far = floatArrayOf(2327f, 0f, 2320f, 2334f, 0.0447f, 2.39f)
    private val jump = floatArrayOf(1346f, 0f, 1294.25f, 1397.75f, 0.00195f, 17.28f)

    @Test
    fun parsesRealReadings() {
        assertEquals(TofSample(75f, 0.625f), TofValues.parse(near))
        assertEquals(2327f, TofValues.parse(far)!!.distanceMm, 0f)
        assertTrue(TofValues.parse(far)!!.reliable)
    }

    @Test
    fun jumpWithZeroStatusIsUnreliable() {
        assertFalse(TofValues.parse(jump)!!.reliable)
    }

    @Test
    fun allowedErrorGrowsWithDistance() {
        // 对着 2 m 外却报半米的假读数，和 2.6 m 处误差差不多大的真读数
        assertFalse(TofSample(496f, 7.5f).reliable)
        assertTrue(TofSample(2577f, 8.1f).reliable)
        assertFalse(TofSample(2900f, 10.5f).reliable)
        assertTrue(TofSample(-9f, 0.61f).reliable)
    }

    @Test
    fun scaleStopsAtBothEnds() {
        assertEquals(0f, TofMath.scalePosition(-5f), 0f)
        assertEquals(0.5f, TofMath.scalePosition(1500f), 1e-6f)
        assertEquals(1f, TofMath.scalePosition(4000f), 0f)
    }

    @Test
    fun rejectsOtherLayouts() {
        assertNull(TofValues.parse(floatArrayOf()))
        assertNull(TofValues.parse(near.copyOf(5)))
        assertNull("状态不是 0", TofValues.parse(near.copyOf().also { it[1] = 4f }))
        assertNull("距离不在中点", TofValues.parse(near.copyOf().also { it[0] = 90f }))
        assertNull(TofValues.parse(near.copyOf().also { it[0] = Float.NaN }))
        assertNull(TofValues.parse(near.copyOf().also { it[2] = Float.NaN }))
        assertNull(TofValues.parse(FloatArray(16)))
    }

    @Test
    fun touchingReadsZero() {
        val touching = TofValues.parse(floatArrayOf(-2.5f, 0f, -4f, -1f, 100.59f, 0.58f))
        assertNotNull(touching)
        assertEquals("0.0", TofMath.format(touching!!.distanceMm))
        assertEquals(0f, TofMath.spotDiameterMm(-2.5f), 0f)
    }

    @Test
    fun unitSwitchesAtOneMeter() {
        assertEquals("8.4", TofMath.format(84f))
        assertEquals("99.9", TofMath.format(999.4f))
        assertTrue(TofMath.usesCentimeters(999.4f))
        assertEquals("1.00", TofMath.format(999.6f))
        assertFalse(TofMath.usesCentimeters(999.6f))
        assertEquals("2.33", TofMath.format(2327f))
    }

    /** 停在 1 m 上前后晃几毫米，单位只在第一次换一下。 */
    @Test
    fun `resting at one metre keeps one unit`() {
        val steady = SteadyDistance()
        val units = listOf(985f, 998f, 1001f, 998f, 1002f, 996f, 1000f, 993f, 999f)
            .map { TofMath.usesCentimeters(steady.apply(it)) }
        assertEquals(listOf(true, true, false, false, false, false, false, false, false), units)
    }

    @Test
    fun `moving away from one metre switches the unit once each way`() {
        val steady = SteadyDistance()
        assertEquals("99.6", TofMath.format(steady.apply(996f)))
        assertEquals("1.02", TofMath.format(steady.apply(1020f)))
        assertEquals("99.0", TofMath.format(steady.apply(990f)))
        assertEquals("99.8", TofMath.format(steady.apply(998f)))
        // 隔很远再回来，接着的还是当下的数
        assertEquals("2.33", TofMath.format(steady.apply(2327f)))
        assertEquals("30.0", TofMath.format(steady.apply(300f)))
        assertEquals("1.00", TofMath.format(steady.apply(1001f)))
    }

    /** 从近到远、从远到近各走一遍：写出来的数离真值不超过那一档的回差。 */
    @Test
    fun `the steady distance stays close to the real one`() {
        val steady = SteadyDistance()
        val walk = (0..30_000).map { it / 10f }
        for (mm in walk + walk.asReversed()) {
            val shown = steady.apply(mm)
            val allowed = if (TofMath.usesCentimeters(shown)) 0.76f else 7.6f
            assertEquals("真值 $mm", mm, shown, allowed)
        }
    }

    @Test
    fun spotGrowsWithDistance() {
        assertEquals(443f, TofMath.spotDiameterMm(1000f), 1f)
        assertEquals(1330f, TofMath.spotDiameterMm(3000f), 2f)
    }

    @Test
    fun onlyReliableDistancesAreShown() {
        assertEquals(75f, TofValues.distanceMm(near)!!, 0f)
        assertNull(TofValues.distanceMm(jump))
        // 已经挑出来的距离原样返回
        assertEquals(75f, TofValues.distanceMm(floatArrayOf(75f))!!, 0f)
        assertNull(TofValues.distanceMm(floatArrayOf(Float.NaN)))
    }

    @Test
    fun shortGapsKeepTheLastDistance() {
        val hold = TofHold()
        assertNull(hold.accept(jump, 0L))
        assertEquals(75f, hold.accept(near, 1_000_000_000L)!!, 0f)
        assertEquals(75f, hold.accept(jump, 1_400_000_000L)!!, 0f)
        assertNull(hold.accept(jump, 1_600_000_000L))
        assertEquals(2327f, hold.accept(far, 1_700_000_000L)!!, 0f)
    }

    @Test
    fun `pixels on the scale stop growing past its end`() {
        assertTrue(TofMath.pixelsBetween(1000f, 1001f) in 0.2f..0.6f)
        assertEquals(0f, TofMath.pixelsBetween(3200f, 3900f), 0f)
    }
}
