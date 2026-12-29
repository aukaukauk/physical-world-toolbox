package dev.toolbox.feature.inputtest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

class StickMathTest {

    private fun circle(radius: Float, points: Int = 360, turns: Double = 1.0): StickTracker {
        val t = StickTracker()
        for (i in 0 until points) {
            val a = i.toDouble() / points * 2 * PI * turns
            t.add((radius * cos(a)).toFloat(), (radius * sin(a)).toFloat())
        }
        return t
    }

    @Test
    fun `a unit circle is round`() {
        val r = circle(1f).roundness()
        assertNotNull(r.error)
        assertTrue("误差 ${r.error}", r.error!! < 0.001f)
        assertEquals(0, r.missingSectors)
    }

    @Test
    fun `a circle that only reaches 0_9 is ten percent off`() {
        assertEquals(0.100f, circle(0.9f).roundness().error!!, 0.001f)
    }

    @Test
    fun `a stick that fills the square is about sixteen point six percent off`() {
        val t = StickTracker()
        // 沿正方形的边密采样（输出是整个正方形的摇杆）
        val steps = 2000
        for (i in 0 until steps) {
            val a = i.toDouble() / steps * 2 * PI
            val c = cos(a)
            val s = sin(a)
            val k = 1.0 / max(abs(c), abs(s))
            t.add((c * k).toFloat(), (s * k).toFloat())
        }
        assertEquals(0.166f, t.roundness().error!!, 0.01f)
    }

    @Test
    fun `half a turn is not enough and says how many sectors are missing`() {
        val r = circle(1f, points = 180, turns = 0.5).roundness()
        assertNull(r.error)
        // 半圈覆盖 18 段左右，离出数要的 32 段还差 14 段左右
        assertTrue("还差 ${r.missingSectors}", r.missingSectors in 12..15)
    }

    @Test
    fun `points near the centre do not count`() {
        val t = circle(0.4f)
        val r = t.roundness()
        assertNull(r.error)
        assertEquals(StickMath.SECTORS_NEEDED, r.missingSectors)
        assertEquals(360, t.trailSize)
    }

    @Test
    fun `clearing forgets the sectors and the trail but keeps the position`() {
        val t = circle(1f)
        t.clear()
        assertNull(t.roundness().error)
        assertEquals(0, t.trailSize)
        assertEquals(0, t.trail().size)
        assertTrue(t.hasData)
    }

    @Test
    fun `the trail keeps only the last 512 points in order`() {
        val t = StickTracker()
        for (i in 0 until 600) t.add(i / 1000f, 0f)
        val trail = t.trail()
        assertEquals(512, trail.size)
        assertEquals(88 / 1000f, trail.xs.first(), 0f)
        assertEquals(599 / 1000f, trail.xs.last(), 0f)
        assertEquals(599 / 1000f, t.x, 0f)
    }

    @Test
    fun `the trail is copied again only after it changed`() {
        val t = circle(1f, points = 10)
        val first = t.trail()
        assertSame(first, t.trail())
        t.add(0.5f, 0f)
        val second = t.trail()
        assertNotSame(first, second)
        assertEquals(10, first.size)
        assertEquals(11, second.size)
        assertEquals(0.5f, second.xs.last(), 0f)
        t.clear()
        assertEquals(0, t.trail().size)
        assertEquals(11, second.size)
    }

    @Test
    fun `sectors cover the whole turn`() {
        assertEquals(0, StickMath.sectorOf(-1f, -0.0001f))
        assertEquals(18, StickMath.sectorOf(1f, 0.0001f))
        assertEquals(35, StickMath.sectorOf(-1f, 0f))
    }

    @Test
    fun `rest averages the samples`() {
        val r = StickMath.rest(List(50) { StickPoint(0.03f, -0.04f) })!!
        assertEquals(0.03f, r.meanX, 1e-6f)
        assertEquals(-0.04f, r.meanY, 1e-6f)
        assertEquals(0.05f, r.offset, 1e-6f)
        assertEquals(0f, r.jitter, 1e-6f)
        assertFalse(r.moved)
    }

    @Test
    fun `a push during the rest measurement is flagged`() {
        val samples = List(50) { StickPoint(0.03f, -0.04f) } + StickPoint(0.8f, 0f)
        val r = StickMath.rest(samples)!!
        assertTrue(r.moved)
        assertTrue(r.jitter > 0.7f)
    }

    @Test
    fun `rest of nothing is null`() {
        assertNull(StickMath.rest(emptyList()))
    }
}
