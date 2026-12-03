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
    fun `unwrap keeps a continuous angle`() {
        var a = 350f
        for (h in listOf(355f, 359f, 2f, 8f, 1f, 358f, 340f)) a = AngleMath.unwrap(a, h)
        assertEquals(340f, a, 1e-3f)

        a = 0f
        val sequence = listOf(10f, 100f, 190f, 280f, 10f, 100f) // 一直顺时针转了一圈多
        for (h in sequence) a = AngleMath.unwrap(a, h)
        assertEquals(460f, a, 1e-3f)

        assertEquals(361f, AngleMath.unwrap(359f, 1f), 1e-4f)
        assertEquals(-1f, AngleMath.unwrap(1f, 359f), 1e-4f)
        assertEquals(358f, AngleMath.unwrap(361f, 358f), 1e-4f)
    }

    @Test
    fun `angle low pass smooths across the seam`() {
        val lp = AngleLowPass(0.1f)
        assertEquals(355f, lp.update(355f, 0L), 1e-4f)
        // 1 秒后（10 τ）应几乎到达 5°，途中不经过 180°
        var t = 0L
        var v = 355f
        repeat(50) {
            t += 20_000_000L
            v = lp.update(5f, t)
            val d = AngleMath.difference(355f, v)
            assert(d in -0.01f..10.01f) { "went the long way: $v" }
        }
        assertEquals(0f, AngleMath.difference(5f, v), 0.01f)
    }

    @Test
    fun `low pass follows time constant`() {
        val lp = LowPass(0.1f)
        lp.update(floatArrayOf(0f), 0L)
        // 一个时间常数后走完 63%
        val v = lp.update(floatArrayOf(1f), 100_000_000L)[0]
        assertEquals(0.632f, v, 1e-3f)
        // 间隔超过 1 秒：直接采用新值
        assertEquals(5f, lp.update(floatArrayOf(5f), 2_000_000_000L)[0], 0f)
        assertEquals(1f, LowPass.alpha(0.02f, 0f), 0f)
    }
}
