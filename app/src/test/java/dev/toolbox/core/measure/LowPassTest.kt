package dev.toolbox.core.measure

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LowPassTest {

    private val ms = 1_000_000L

    @Test
    fun nonFiniteInputDoesNotPoisonTheState() {
        val f = LowPass(0.1f)
        f.update(floatArrayOf(1f, 2f, 3f), 0L)
        // NaN 读数：返回旧值，状态不变
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), f.update(floatArrayOf(Float.NaN, 2f, 3f), 20 * ms), 0f)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), f.update(floatArrayOf(1f, Float.POSITIVE_INFINITY, 3f), 40 * ms), 0f)
        // 之后的正常读数照常平滑，不会一直是 NaN
        val next = f.update(floatArrayOf(2f, 2f, 3f), 60 * ms)
        assertTrue(next.all { it.isFinite() })
        assertTrue(next[0] > 1f && next[0] < 2f)
    }

    @Test
    fun nonFiniteFirstInputIsPassedThroughButNotStored() {
        val f = LowPass(0.1f)
        val out = f.update(floatArrayOf(Float.NaN, 0f, 0f), 0L)
        assertTrue(out[0].isNaN())
        assertEquals(null, f.value)
        assertArrayEquals(floatArrayOf(1f, 1f, 1f), f.update(floatArrayOf(1f, 1f, 1f), 20 * ms), 0f)
    }

    @Test
    fun angleLowPassIgnoresNonFinite() {
        val f = AngleLowPass(0.1f)
        assertEquals(10f, f.update(10f, 0L), 0f)
        assertEquals(10f, f.update(Float.NaN, 20 * ms), 0f)
        assertEquals(10f, f.value!!, 0f)
        assertTrue(f.update(20f, 40 * ms).isFinite())
    }
}
