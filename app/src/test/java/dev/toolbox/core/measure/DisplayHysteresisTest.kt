package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayHysteresisTest {

    @Test
    fun `values hovering on a rounding boundary do not flicker`() {
        val h = DisplayHysteresis(step = 0.1f)
        val shown = listOf(1.04f, 1.06f, 1.04f, 1.06f, 1.049f, 1.051f).map { h.apply(it) }
        assertTrue("shown $shown", shown.all { it == shown.first() })
    }

    @Test
    fun `a slow ramp is followed one step at a time and lands on the final value`() {
        val h = DisplayHysteresis(step = 0.1f)
        val shown = (0..100).map { h.apply(1f + it / 100f) }
        // 只往上走，每次一位
        assertTrue(shown.zipWithNext().all { (a, b) -> b >= a && b - a <= 0.1001f })
        assertEquals(2f, shown.last(), 1e-4f)
        // 回头走 0.05 不变，走够 0.075 才变
        assertEquals(2f, h.apply(1.95f), 1e-4f)
        assertEquals(1.9f, h.apply(1.92f), 1e-4f)
    }

    @Test
    fun `angles near north stay put instead of jumping between 359 and 0`() {
        val h = DisplayHysteresis(step = 1f, period = 360f)
        val first = h.apply(359.6f)
        val shown = listOf(0.4f, 359.4f, 0.3f, 359.7f).map { h.apply(it) }
        assertEquals(0f, first, 0f)
        assertTrue("shown $shown", shown.all { it == 0f })
        // 真的转开了就跟着变，差值沿短的方向算
        assertEquals(358f, h.apply(358.2f), 0f)
        assertEquals(1f, h.apply(1.2f), 0f)
    }

    @Test
    fun `non-finite values pass through and reset starts over`() {
        val h = DisplayHysteresis(step = 1f)
        assertEquals(5f, h.apply(5.2f), 0f)
        assertTrue(h.apply(Float.NaN).isNaN())
        assertEquals(5f, h.apply(5.6f), 0f)
        h.reset()
        assertEquals(6f, h.apply(5.6f), 0f)
    }
}
