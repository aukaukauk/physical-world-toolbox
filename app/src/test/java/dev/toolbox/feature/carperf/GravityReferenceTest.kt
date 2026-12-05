package dev.toolbox.feature.carperf

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GravityReferenceTest {

    private val second = 1_000_000_000L
    private val base = 10 * second
    private val g = doubleArrayOf(1.2, -2.3, 9.4)

    /** 第 [from] 到 [to] 秒按 60 Hz 喂 [vector]，奇偶样本各加减 0.2 的抖动（平均为 0）。 */
    private fun GravityReference.feed(from: Int, to: Int, vector: DoubleArray = g) {
        for (i in from * 60 + 1..to * 60) {
            val wobble = if (i % 2 == 0) 0.2 else -0.2
            onAccel(base + i * second / 60, (vector[0] + wobble).toFloat(), vector[1].toFloat(), (vector[2] - wobble).toFloat())
        }
    }

    @Test
    fun `two still seconds make it valid and equal to the mean`() {
        val ref = GravityReference()
        ref.feed(0, 0)
        assertFalse(ref.onFix(base, 0.0, null))
        ref.feed(0, 1)
        ref.onFix(base + second, 0.1, null)
        assertFalse("一个平稳秒还不够", ref.valid)
        assertNull(ref.vector)
        ref.feed(1, 2)
        ref.onFix(base + 2 * second, 0.2, null)
        assertTrue(ref.valid)
        assertArrayEquals(g, ref.vector, 1e-3)
    }

    @Test
    fun `a second with speed changing by 1 m per s is not merged`() {
        val ref = GravityReference()
        ref.onFix(base, 10.0, 90.0)
        ref.feed(0, 1)
        ref.onFix(base + second, 11.0, 90.0)
        assertEquals(0, ref.steadyCount)
        // 直线匀速的一秒可以并入
        ref.feed(1, 2)
        ref.onFix(base + 2 * second, 11.1, 90.0)
        assertEquals(1, ref.steadyCount)
    }

    @Test
    fun `turning 5 degrees per second is not merged`() {
        val ref = GravityReference()
        ref.onFix(base, 15.0, 358.0)
        ref.feed(0, 1)
        ref.onFix(base + second, 15.0, 3.0)
        assertEquals(0, ref.steadyCount)
        // 没给方向角也不算直线
        ref.feed(1, 2)
        ref.onFix(base + 2 * second, 15.0, null)
        assertEquals(0, ref.steadyCount)
    }

    @Test
    fun `moving the mount resets the reference and reports it`() {
        val ref = GravityReference()
        ref.onFix(base, 0.0, null)
        for (s in 1..3) {
            ref.feed(s - 1, s)
            assertFalse(ref.onFix(base + s * second, 0.0, null))
        }
        assertTrue(ref.valid)
        // 绕 x 轴转 10°
        val a = Math.toRadians(10.0)
        val tilted = doubleArrayOf(g[0], g[1] * cos(a) - g[2] * sin(a), g[1] * sin(a) + g[2] * cos(a))
        ref.feed(3, 4, tilted)
        assertTrue(ref.onFix(base + 4 * second, 0.0, null))
        assertFalse(ref.valid)
        ref.feed(4, 5, tilted)
        ref.onFix(base + 5 * second, 0.0, null)
        assertTrue(ref.valid)
        assertArrayEquals(tilted, ref.vector, 1e-3)
    }

    @Test
    fun `too few samples or a long gap are skipped`() {
        val ref = GravityReference()
        ref.onFix(base, 0.0, null)
        ref.onAccel(base + second / 2, 0f, 0f, 9.8f)
        ref.onFix(base + second, 0.0, null)
        assertEquals(0, ref.steadyCount)
        ref.feed(1, 5)
        ref.onFix(base + 5 * second, 0.0, null)
        assertEquals(0, ref.steadyCount)
    }

    @Test
    fun `bearing difference wraps around north`() {
        assertEquals(5.0, GravityReference.bearingDifference(358.0, 3.0), 1e-9)
        assertEquals(-5.0, GravityReference.bearingDifference(3.0, 358.0), 1e-9)
        assertEquals(-170.0, GravityReference.bearingDifference(10.0, 200.0), 1e-9)
    }
}
