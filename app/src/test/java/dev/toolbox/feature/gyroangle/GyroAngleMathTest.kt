package dev.toolbox.feature.gyroangle

import org.junit.Assert.assertEquals
import org.junit.Test

class GyroAngleMathTest {

    @Test
    fun `supplement, half and format`() {
        assertEquals(142.6f, GyroAngleMath.supplement(37.4f), 1e-4f)
        assertEquals(18.7f, GyroAngleMath.half(37.4f), 1e-4f)
        assertEquals("37.4", GyroAngleMath.format(37.42f))
        assertEquals("0.0", GyroAngleMath.format(0f))
        assertEquals("180.0", GyroAngleMath.format(180f))
        assertEquals("—", GyroAngleMath.format(null))
        assertEquals("—", GyroAngleMath.format(Float.NaN))
    }
}
