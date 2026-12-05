package dev.toolbox.feature.doppler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class DopplerMathTest {

    @Test
    fun `a 52_41 Hz shift on 18 kHz is one metre per second`() {
        assertEquals(1.000, DopplerMath.velocity(52.41, 18_000.0), 0.001)
    }

    @Test
    fun `a reflected shift is halved and a lower frequency is negative`() {
        assertEquals(0.500, DopplerMath.velocity(52.41, 18_000.0, reflected = true), 0.001)
        assertEquals(-1.000, DopplerMath.velocity(-52.41, 18_000.0), 0.001)
    }

    @Test
    fun `speeds format with a sign and two decimals`() {
        assertEquals("0.00", DopplerMath.formatSpeed(0.004))
        assertEquals("0.00", DopplerMath.formatSpeed(-0.004))
        assertEquals("+0.42", DopplerMath.formatSpeed(0.42))
        assertEquals("−1.30", DopplerMath.formatSpeed(-1.3))
        assertNull(DopplerMath.formatSpeed(null))
        assertNull(DopplerMath.formatSpeed(Double.NaN))
        assertEquals("+1.23 m/s", DopplerMath.formatSpeedWithUnit(1.234))
        assertNull(DopplerMath.formatSpeedWithUnit(null))
    }

    @Test
    fun `shift, level and carrier format`() {
        assertEquals("+52.4", DopplerMath.formatShift(52.41))
        assertEquals("−26.2", DopplerMath.formatShift(-26.2))
        assertNull(DopplerMath.formatShift(null))
        assertEquals("−31 dBFS", DopplerMath.formatDbfs(10.0.pow(-31.0 / 20)))
        assertEquals("0 dBFS", DopplerMath.formatDbfs(1.0))
        assertNull(DopplerMath.formatDbfs(0.0))
        assertNull(DopplerMath.formatDbfs(null))
        assertEquals("18", DopplerMath.formatKhz(18_000.0))
        assertEquals("6", DopplerMath.formatKhz(6_000.0))
        assertEquals("19.5", DopplerMath.formatKhz(19_500.0))
    }

    @Test
    fun `carriers and bin width`() {
        assertEquals(18_000.0, DopplerMath.carrierHz(DopplerMath.DEFAULT_CARRIER), 0.0)
        assertEquals(18_000.0, DopplerMath.carrierHz(99), 0.0)
        assertFalse(DopplerMath.isNearUltrasound(0))
        assertTrue(DopplerMath.isNearUltrasound(1))
        assertTrue(DopplerMath.isNearUltrasound(2))
        assertEquals(1500.0, DopplerMath.basebandRate(48_000), 1e-9)
        assertEquals(5.859375, DopplerMath.binHz(48_000), 1e-9)
        // 20 °C 的声速
        assertEquals(343.42, DopplerMath.SPEED_OF_SOUND, 1e-9)
    }
}
