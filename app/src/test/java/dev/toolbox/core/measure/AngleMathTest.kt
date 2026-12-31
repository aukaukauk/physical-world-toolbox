package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Test

class AngleMathTest {

    @Test
    fun `normalize wraps into 0 to 360`() {
        assertEquals(0f, AngleMath.normalize(0f), 0f)
        assertEquals(0f, AngleMath.normalize(360f), 0f)
        assertEquals(359f, AngleMath.normalize(-1f), 1e-4f)
        assertEquals(10f, AngleMath.normalize(730f), 1e-4f)
        assertEquals(350f, AngleMath.normalize(-730f), 1e-4f)
        // 极小的负数不能变成 360
        val tiny = AngleMath.normalize(-1e-7f)
        assert(tiny >= 0f && tiny < 360f) { "$tiny" }
    }

    @Test
    fun `difference takes the short way across the seam`() {
        assertEquals(2f, AngleMath.difference(359f, 1f), 1e-4f)
        assertEquals(-2f, AngleMath.difference(1f, 359f), 1e-4f)
        assertEquals(20f, AngleMath.difference(350f, 10f), 1e-4f)
        assertEquals(-20f, AngleMath.difference(10f, 350f), 1e-4f)
        assertEquals(90f, AngleMath.difference(0f, 90f), 1e-4f)
        assertEquals(-90f, AngleMath.difference(0f, 270f), 1e-4f)
        assertEquals(0f, AngleMath.difference(720f, 0f), 1e-4f)
    }

    @Test
    fun `difference at exactly half a turn is plus 180`() {
        assertEquals(180f, AngleMath.difference(0f, 180f), 1e-4f)
        assertEquals(180f, AngleMath.difference(180f, 0f), 1e-4f)
        assertEquals(180f, AngleMath.difference(90f, 270f), 1e-4f)
    }

    @Test
    fun `difference with unwrapped inputs`() {
        assertEquals(2f, AngleMath.difference(719f, 1f), 1e-3f)
        assertEquals(-2f, AngleMath.difference(-359f, -1f - 360f), 1e-3f)
    }

    @Test
    fun `lerp goes through north not south`() {
        assertEquals(0f, AngleMath.lerp(350f, 10f, 0.5f), 1e-4f)
        assertEquals(355f, AngleMath.lerp(350f, 10f, 0.25f), 1e-4f)
        assertEquals(5f, AngleMath.lerp(10f, 350f, 0.25f), 1e-4f)
        assertEquals(10f, AngleMath.lerp(350f, 10f, 1f), 1e-4f)
        assertEquals(350f, AngleMath.lerp(350f, 10f, 0f), 1e-4f)
    }

    @Test
    fun `signed degrees use explicit signs and a true minus`() {
        assertEquals("+1.2°", AngleMath.formatSigned(1.24f))
        assertEquals("−0.8°", AngleMath.formatSigned(-0.76f))
        assertEquals("−5.8°", AngleMath.formatSigned(-5.83f))
        assertEquals("0.0°", AngleMath.formatSigned(-0.04f))
        assertEquals("0.0°", AngleMath.formatSigned(0.04f))
        assertEquals("+45.0°", AngleMath.formatSigned(44.96f))
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals("—", AngleMath.formatSigned(bad))
        }
    }
}
