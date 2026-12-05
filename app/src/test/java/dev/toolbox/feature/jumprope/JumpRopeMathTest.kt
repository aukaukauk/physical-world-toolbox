package dev.toolbox.feature.jumprope

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JumpRopeMathTest {

    @Test
    fun `magnitude is in units of standard gravity`() {
        assertEquals(1.0, JumpRopeMath.magnitudeG(0f, 0f, 9.80665f), 1e-6)
        assertEquals(1.0, JumpRopeMath.magnitudeG(-9.80665f, 0f, 0f), 1e-6)
        assertEquals(5.0 / 9.80665, JumpRopeMath.magnitudeG(3f, 4f, 0f), 1e-6)
    }

    @Test
    fun `median of odd and even counts`() {
        assertEquals(3.0, medianOf(listOf(5L, 1L, 3L)), 0.0)
        assertEquals(2.5, medianOf(listOf(4L, 1L, 3L, 2L)), 0.0)
        assertEquals(7.0, medianOf(listOf(7L)), 0.0)
    }

    @Test
    fun `formatting`() {
        assertEquals("0", JumpRopeMath.formatCount(0))
        assertEquals("1234", JumpRopeMath.formatCount(1234))
        assertEquals("150", JumpRopeMath.formatCadence(149.6))
        assertEquals("149", JumpRopeMath.formatCadence(149.4))
        assertEquals("1.8", JumpRopeMath.formatG(1.8))
        assertEquals("0.5", JumpRopeMath.formatG(0.5))
    }

    @Test
    fun `every sensitivity has its flight line below its landing line and walking out of reach on medium`() {
        Sensitivity.entries.forEach { s -> assertTrue(s.name, s.lowG < 1.0 && s.highG > 1.0) }
        // 走路时口袋里大约 0.6–1.6 g（估计）：中档两条线都够不着
        assertTrue(Sensitivity.MEDIUM.lowG < 0.6 && Sensitivity.MEDIUM.highG > 1.6)
        assertTrue(Sensitivity.HIGH.highG < Sensitivity.MEDIUM.highG && Sensitivity.MEDIUM.highG < Sensitivity.LOW.highG)
    }
}
