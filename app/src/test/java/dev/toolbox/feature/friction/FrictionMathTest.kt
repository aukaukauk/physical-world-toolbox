package dev.toolbox.feature.friction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class FrictionMathTest {

    @Test
    fun `apparent angle is zero when lying flat and follows the board`() {
        assertEquals(0.0, FrictionMath.apparentAngleDeg(0f, 0f, 9.81f), 1e-9)
        val th = Math.toRadians(30.0)
        val x = (9.81 * sin(th)).toFloat()
        val z = (9.81 * cos(th)).toFloat()
        assertEquals(30.0, FrictionMath.apparentAngleDeg(x, 0f, z), 0.01)
        // 坡向在另一个轴上、屏幕朝下都一样
        assertEquals(30.0, FrictionMath.apparentAngleDeg(0f, -x, -z), 0.01)
        // 两个面内分量合起来算
        assertEquals(45.0, FrictionMath.apparentAngleDeg(3f, 4f, 5f), 0.01)
    }

    @Test
    fun `ratio is planar over normal`() {
        assertEquals(1.0, FrictionMath.ratio(3f, 4f, -5f), 1e-9)
        assertEquals(Double.POSITIVE_INFINITY, FrictionMath.ratio(1f, 0f, 0f), 0.0)
    }

    @Test
    fun `mu is the tangent of the angle`() {
        assertEquals(1.0, FrictionMath.mu(45.0), 1e-12)
        assertEquals(0.5, FrictionMath.mu(26.565), 1e-4)
        assertEquals(0.0, FrictionMath.mu(0.0), 1e-12)
    }

    @Test
    fun `magnitude is in g`() {
        assertEquals(1.0, FrictionMath.magnitudeG(0f, 0f, FrictionMath.G.toFloat()), 1e-6)
        assertEquals(5.0 / FrictionMath.G, FrictionMath.magnitudeG(3f, 4f, 0f), 1e-9)
    }

    @Test
    fun `median handles odd and even counts`() {
        assertEquals(3.0, FrictionMath.median(listOf(5.0, 1.0, 3.0)), 0.0)
        assertEquals(2.5, FrictionMath.median(listOf(4.0, 1.0, 3.0, 2.0)), 0.0)
        assertEquals(7.0, FrictionMath.median(listOf(7.0)), 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `median of nothing is an error`() {
        FrictionMath.median(emptyList())
    }

    @Test
    fun `mean of the history`() {
        assertEquals(0.46, FrictionMath.mean(listOf(0.45, 0.47))!!, 1e-12)
        assertNull(FrictionMath.mean(emptyList()))
    }

    @Test
    fun `formatting uses two decimals for mu and one for angles and rates`() {
        assertEquals("0.47", FrictionMath.formatMu(0.466))
        assertEquals("2.75", FrictionMath.formatMu(2.746))
        assertEquals("25.3°", FrictionMath.formatAngle(25.26))
        assertEquals("0.0°", FrictionMath.formatAngle(0.0))
        assertEquals("2.1", FrictionMath.formatRate(2.06))
        assertEquals("−0.8", FrictionMath.formatRate(-0.84))
        // 四舍五入成 0 的负数不带负号
        assertEquals("0.0", FrictionMath.formatRate(-0.04))
    }

    @Test
    fun `formatting ignores the default locale`() {
        val saved = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("0.47", FrictionMath.formatMu(0.47))
            assertEquals("25.3°", FrictionMath.formatAngle(25.3))
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }
}
