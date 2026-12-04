package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AutoRangeTest {

    private fun step(previous: AxisWindow?, lo: Float, hi: Float, t: Long, smooth: Boolean = true) =
        settleAutoRange(previous, lo, hi, t, smooth)

    @Test
    fun `first frame shows the needed range`() {
        val w = step(null, -1f, 11f, 1_000)
        assertEquals(-1f, w.lo, 0f)
        assertEquals(11f, w.hi, 0f)
        assertFalse(w.shrinking)
    }

    @Test
    fun `growing is immediate on the side that needs it`() {
        val w0 = step(null, 0f, 10f, 0)
        val w1 = step(w0, -5f, 10f, 16)
        assertEquals(-5f, w1.lo, 0f)
        assertEquals(10f, w1.hi, 0f)
        val w2 = step(w1, -5f, 30f, 32)
        assertEquals(30f, w2.hi, 0f)
    }

    @Test
    fun `a slightly smaller need does not move the axis`() {
        val w0 = step(null, 0f, 10f, 0)
        // 需要的范围只小了 20%：没超过回差，纵轴不动，曲线不抖
        val w1 = step(w0, 1f, 9f, 500)
        assertEquals(0f, w1.lo, 0f)
        assertEquals(10f, w1.hi, 0f)
        assertFalse(w1.shrinking)
    }

    @Test
    fun `a much smaller need shrinks gradually and then lands exactly`() {
        var w = step(null, 0f, 100f, 0)
        w = step(w, 0f, 10f, 16)
        assertTrue(w.shrinking)
        assertTrue("一帧以后还没收到位", w.hi > 10f && w.hi < 100f)
        var last = w.hi
        var t = 16L
        var frames = 0
        while (w.shrinking) {
            t += 16
            frames++
            w = step(w, 0f, 10f, t)
            assertTrue("只收不涨", w.hi <= last)
            last = w.hi
            assertTrue("不会收不完", frames < 1_000)
        }
        assertEquals(0f, w.lo, 0f)
        assertEquals(10f, w.hi, 0f)
        // 大约两三秒收完，不是一下子
        assertTrue("frames=$frames", frames * 16 in 1_000..4_000)
    }

    @Test
    fun `the axis always covers what is needed`() {
        val rnd = Random(7)
        var w: AxisWindow? = null
        var t = 0L
        repeat(5_000) {
            val mid = rnd.nextFloat() * 40f - 20f
            val half = 0.1f + rnd.nextFloat() * if (rnd.nextInt(20) == 0) 50f else 3f
            val lo = mid - half
            val hi = mid + half
            t += rnd.nextLong(0, 40)
            w = step(w, lo, hi, t)
            assertTrue("lo ${w!!.lo} > $lo", w!!.lo <= lo)
            assertTrue("hi ${w!!.hi} < $hi", w!!.hi >= hi)
        }
    }

    @Test
    fun `without smoothing a loose axis snaps to the need`() {
        val w0 = step(null, 0f, 100f, 0, smooth = false)
        val w1 = step(w0, 0f, 10f, 16, smooth = false)
        assertEquals(10f, w1.hi, 0f)
        assertFalse(w1.shrinking)
    }

    @Test
    fun `data replaced without time moving shows the new range at once`() {
        // 记录详情换一列：缓冲整段换掉，最新时间不变
        val w0 = step(null, 0f, 100f, 5_000)
        val w1 = step(w0, 2f, 3f, 5_000)
        assertEquals(2f, w1.lo, 0f)
        assertEquals(3f, w1.hi, 0f)
        // 同一份数据再画一次：原样
        assertSame(w1, step(w1, 2f, 3f, 5_000))
    }

    @Test
    fun `time going backwards starts over`() {
        val w0 = step(null, 0f, 100f, 5_000)
        val w1 = step(w0, 0f, 10f, 100)
        assertEquals(10f, w1.hi, 0f)
        assertFalse(w1.shrinking)
    }

    @Test
    fun `an unchanged frame returns the same window`() {
        val w0 = step(null, 0f, 10f, 0)
        val w1 = step(w0, 0f, 10f, 16)
        assertEquals(w0.lo, w1.lo, 0f)
        assertEquals(w0.hi, w1.hi, 0f)
    }
}
