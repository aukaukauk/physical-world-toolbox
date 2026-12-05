package dev.toolbox.feature.pdr

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PdrSessionTest {

    private val second = 1_000_000_000L
    private val stride = 0.7

    /** 从 [start] 开始，每 0.5 秒一步，方向都是 [heading]。 */
    private fun PdrSession.walk(n: Int, heading: Float?, start: Long = second, floor: Int = 0): PdrSession {
        var s = this
        for (i in 0 until n) s = s.onStep(start + i * second / 2, heading, stride, floor)
        return s
    }

    @Test
    fun `start puts the origin down and records`() {
        val s = PdrSession().start(0)
        assertEquals(PdrState.RECORDING, s.state)
        assertEquals(listOf(PdrPoint(0.0, 0.0)), s.points)
        assertEquals(0, s.steps)
    }

    @Test
    fun `gyro mode measures from the first step heading so the walk goes up the map`() {
        val s = PdrSession(mode = HeadingMode.GYRO).start(0).walk(10, 137f)
        assertEquals(137f, s.headingRef!!, 0f)
        val last = s.points.last()
        assertEquals(0.0, last.east, 1e-9)
        assertEquals(7.0, last.north, 1e-9)
        assertEquals(7.0, s.distanceMeters, 1e-9)
    }

    @Test
    fun `compass mode draws the walk along the real heading`() {
        val s = PdrSession(mode = HeadingMode.COMPASS).start(0).walk(10, 137f)
        assertNull(s.headingRef)
        val last = s.points.last()
        val r = Math.toRadians(137.0)
        assertEquals(7 * sin(r), last.east, 1e-6)
        assertEquals(7 * cos(r), last.north, 1e-6)
    }

    @Test
    fun `a step without heading only counts`() {
        val s = PdrSession().start(0).walk(3, null)
        assertEquals(3, s.steps)
        assertEquals(1, s.points.size)
        assertEquals(0.0, s.distanceMeters, 0.0)
        assertNull(s.headingRef)
    }

    @Test
    fun `steps are ignored while idle or stopped`() {
        val idle = PdrSession()
        assertSame(idle, idle.onStep(second, 0f, stride, 0))
        val stopped = PdrSession().start(0).walk(2, 0f).stop(2 * second)
        assertSame(stopped, stopped.onStep(3 * second, 0f, stride, 0))
    }

    @Test
    fun `steps from before the start are dropped`() {
        val s = PdrSession().start(5 * second)
        assertSame(s, s.onStep(4 * second, 0f, stride, 0))
        assertEquals(1, s.onStep(5 * second, 0f, stride, 0).steps)
    }

    @Test
    fun `a repeated step event is counted once`() {
        val s = PdrSession().start(0).onStep(second, 0f, stride, 0)
        assertSame(s, s.onStep(second, 0f, stride, 0))
        assertSame(s, s.onStep(second / 2, 0f, stride, 0))
    }

    @Test
    fun `resuming continues from the last point with the same reference`() {
        val first = PdrSession(mode = HeadingMode.GYRO).start(0).walk(4, 90f).stop(3 * second)
        val resumed = first.start(10 * second)
        assertEquals(first.points, resumed.points)
        val after = resumed.walk(2, 180f, start = 11 * second)
        assertEquals(90f, after.headingRef!!, 0f)
        // 相对出发方向右转了 90°
        val last = after.points.last()
        assertEquals(1.4, last.east, 1e-9)
        assertEquals(2.8, last.north, 1e-9)
        assertEquals(6, after.steps)
    }

    @Test
    fun `elapsed time counts only while recording`() {
        val s = PdrSession().start(0).stop(10 * second).start(20 * second)
        assertEquals(15_000L, s.elapsedMillis(25 * second))
        assertEquals(10_000L, s.stop(20 * second).elapsedMillis(99 * second))
    }

    @Test
    fun `background stop is marked automatic`() {
        val s = PdrSession().start(0).stop(second, auto = true)
        assertTrue(s.autoStopped)
        assertFalse(s.start(2 * second).autoStopped)
    }

    @Test
    fun `reaching the step limit stops and cannot resume`() {
        var s = PdrSession(mode = HeadingMode.COMPASS).start(0)
        for (i in 1..PdrSession.MAX_STEPS) s = s.onStep(i * second / 2, 0f, stride, 0)
        assertEquals(PdrState.STOPPED, s.state)
        assertTrue(s.limitReached)
        assertEquals(PdrSession.MAX_STEPS, s.steps)
        assertFalse(s.canStart)
        assertSame(s, s.start(100_000 * second))
    }

    @Test
    fun `clearing goes back to idle and keeps the mode`() {
        val s = PdrSession(mode = HeadingMode.COMPASS).start(0).walk(3, 0f).cleared()
        assertEquals(PdrState.IDLE, s.state)
        assertEquals(HeadingMode.COMPASS, s.mode)
        assertTrue(s.points.isEmpty())
        assertEquals(0, s.steps)
    }

    @Test
    fun `mode can only change while idle`() {
        assertEquals(HeadingMode.COMPASS, PdrSession().withMode(HeadingMode.COMPASS).mode)
        val recording = PdrSession().start(0)
        assertSame(recording, recording.withMode(HeadingMode.COMPASS))
    }

    @Test
    fun `heading window runs from the previous step but at most one second back`() {
        val s = PdrSession().start(0)
        assertEquals((3 * second - second / 2)..3 * second, s.headingWindow(3 * second))
        val after = s.onStep(3 * second, 0f, stride, 0)
        assertEquals((3 * second)..(3 * second + second / 2), after.headingWindow(3 * second + second / 2))
        assertEquals((9 * second)..(10 * second), after.headingWindow(10 * second))
    }

    @Test
    fun `each point keeps the floor it was walked on`() {
        val s = PdrSession().start(0).walk(2, 0f).walk(2, 0f, start = 5 * second, floor = 1)
        assertEquals(listOf(0, 0, 0, 1, 1), s.points.map { it.floor })
    }
}
