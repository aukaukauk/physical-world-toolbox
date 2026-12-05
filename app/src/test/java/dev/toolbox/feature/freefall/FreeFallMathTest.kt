package dev.toolbox.feature.freefall

import org.junit.Assert.assertEquals
import org.junit.Test

class FreeFallMathTest {

    @Test
    fun `cross interpolates linearly to the nanosecond`() {
        assertEquals(5_000_000L, FreeFallMath.cross(0L, 1.0, 10_000_000L, 0.0, 0.5))
        assertEquals(2_500_000L, FreeFallMath.cross(0L, 0.0, 10_000_000L, 2.0, 0.5))
    }

    @Test
    fun `cross with equal values returns the later time`() {
        assertEquals(7L, FreeFallMath.cross(3L, 0.4, 7L, 0.4, 0.5))
    }

    @Test
    fun `height and speed follow free fall`() {
        assertEquals(1.000, FreeFallMath.heightMeters(0.4516), 0.001)
        assertEquals(4.43, FreeFallMath.impactSpeed(0.4516), 0.005)
        assertEquals(0.0, FreeFallMath.heightMeters(0.0), 0.0)
    }

    @Test
    fun `height error is g times t times the sample interval`() {
        assertEquals(0.0221, FreeFallMath.heightError(0.45, 0.005), 0.0001)
    }

    @Test
    fun `magnitude is in units of g`() {
        assertEquals(1.0, FreeFallMath.magnitudeG(0f, 0f, 9.80665f), 1e-6)
        assertEquals(1.0, FreeFallMath.magnitudeG(0f, 0f, -9.80665f), 1e-6)
        assertEquals(5.0 / 9.80665, FreeFallMath.magnitudeG(3f, 4f, 0f), 1e-6)
    }

    @Test
    fun `nanoseconds convert to seconds`() {
        assertEquals(0.4516, FreeFallMath.nanosToSeconds(451_600_000L), 1e-12)
    }

    @Test
    fun `formats two and three decimals with a dot`() {
        assertEquals("0.98", FreeFallMath.formatTwo(0.9812))
        assertEquals("1.00", FreeFallMath.formatTwo(0.99999))
        assertEquals("4.43", FreeFallMath.formatTwo(4.4287))
        assertEquals("0.452", FreeFallMath.formatThree(0.4516))
        assertEquals("0.100", FreeFallMath.formatThree(0.1))
    }

    @Test
    fun `error rounds to whole centimetres and is at least one`() {
        assertEquals("±2", FreeFallMath.formatErrorCm(0.0221))
        assertEquals("±3", FreeFallMath.formatErrorCm(0.026))
        assertEquals("±1", FreeFallMath.formatErrorCm(0.003))
        assertEquals("±1", FreeFallMath.formatErrorCm(0.0))
    }

    @Test
    fun `record derives height, speed and error from the fall time`() {
        val record = FallRecord(1, 451_600_000L, 5_000_000L)
        assertEquals(0.4516, record.fallSeconds, 1e-9)
        assertEquals(1.000, record.heightMeters, 0.001)
        assertEquals(4.43, record.impactSpeed, 0.005)
        assertEquals(9.80665 * 0.4516 * 0.005, record.errorMeters, 1e-9)
    }
}
