package dev.toolbox.feature.laserdistance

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
        assertEquals(TofSample(75f, 0.625f), TofMath.parse(near))
        assertEquals(2327f, TofMath.parse(far)!!.distanceMm, 0f)
        assertTrue(TofMath.parse(far)!!.reliable)
    }

    @Test
    fun jumpWithZeroStatusIsUnreliable() {
        assertFalse(TofMath.parse(jump)!!.reliable)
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
        assertNull(TofMath.parse(floatArrayOf()))
        assertNull(TofMath.parse(near.copyOf(5)))
        assertNull("状态不是 0", TofMath.parse(near.copyOf().also { it[1] = 4f }))
        assertNull("距离不在中点", TofMath.parse(near.copyOf().also { it[0] = 90f }))
        assertNull(TofMath.parse(near.copyOf().also { it[0] = Float.NaN }))
        assertNull(TofMath.parse(near.copyOf().also { it[2] = Float.NaN }))
        assertNull(TofMath.parse(FloatArray(16)))
    }

    @Test
    fun touchingReadsZero() {
        val touching = TofMath.parse(floatArrayOf(-2.5f, 0f, -4f, -1f, 100.59f, 0.58f))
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

    @Test
    fun spotGrowsWithDistance() {
        assertEquals(443f, TofMath.spotDiameterMm(1000f), 1f)
        assertEquals(1330f, TofMath.spotDiameterMm(3000f), 2f)
    }
}
