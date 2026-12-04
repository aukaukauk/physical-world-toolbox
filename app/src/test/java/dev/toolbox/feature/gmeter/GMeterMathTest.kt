package dev.toolbox.feature.gmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GMeterMathTest {

    @Test
    fun `flat at rest reads one g on the vertical axis`() {
        val g = GMeterMath.axesInG(floatArrayOf(0f, 0f, 9.80665f))!!
        assertEquals(0f, g.x, 1e-6f)
        assertEquals(0f, g.y, 1e-6f)
        assertEquals(1f, g.z, 1e-6f)
        assertEquals(1f, g.total, 1e-6f)
    }

    @Test
    fun `conversion and magnitude`() {
        assertEquals(2f, GMeterMath.toG(19.6133f), 1e-5f)
        val g = GMeterMath.axesInG(floatArrayOf(3f * 9.80665f, 4f * 9.80665f, 0f))!!
        assertEquals(5f, g.total, 1e-5f)
        assertNull(GMeterMath.axesInG(floatArrayOf(1f, 2f)))
        assertNull(GMeterMath.axesInG(floatArrayOf(1f, Float.NaN, 2f)))
    }

    @Test
    fun `peak keeps the largest total and remembers saturation`() {
        var p = GPeak()
        assertNull(p.maxG)
        p = p.add(1.01f, false)
        p = p.add(1.42f, false)
        p = p.add(0.98f, false)
        assertEquals(1.42f, p.maxG!!, 0f)
        assertFalse(p.saturated)
        p = p.add(0.5f, true)
        assertEquals(1.42f, p.maxG!!, 0f)
        assertTrue(p.saturated)
        // 非有限值不计，也不换对象（StateFlow 不会多发一次）
        assertSame(p, p.add(Float.NaN, false))
        assertSame(p, p.add(1.0f, false))
    }

    @Test
    fun `saturation is checked per axis against the declared range`() {
        val range = 8f * 9.80665f
        assertFalse(GMeterMath.isSaturated(floatArrayOf(0f, 0f, 9.8f), range))
        assertTrue(GMeterMath.isSaturated(floatArrayOf(0f, -range, 0f), range))
        assertTrue(GMeterMath.isSaturated(floatArrayOf(range * 0.99f, 0f, 0f), range))
        // 量程未知不判断
        assertFalse(GMeterMath.isSaturated(floatArrayOf(1000f, 0f, 0f), 0f))
    }

    @Test
    fun `ball stays inside the outer ring and keeps its direction`() {
        assertEquals(0.3f to -0.4f, GMeterMath.ballPosition(0.3f, -0.4f))
        val (x, y) = GMeterMath.ballPosition(3f, 4f)
        assertEquals(0.6f, x, 1e-6f)
        assertEquals(0.8f, y, 1e-6f)
        assertEquals(0f to 0f, GMeterMath.ballPosition(0f, 0f))
    }

    @Test
    fun `format uses two decimals and a real minus sign`() {
        assertEquals("1.42", GMeterMath.format(1.4249f))
        assertEquals("−0.30", GMeterMath.format(-0.3f))
        assertEquals("0.00", GMeterMath.format(-0.001f))
        assertEquals("0.00", GMeterMath.format(0f))
    }
}
