package dev.toolbox.core.source

import dev.toolbox.core.measure.Trajectory
import kotlin.math.abs
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisibleMotionTest {

    private fun run(values: List<Float>): List<Trajectory<Float>> = runBlocking {
        values.mapIndexed { i, v -> SmoothedFrame(Trajectory.constant(v), i * TICK) }
            .asFlow()
            .visibleMotion { a, b -> abs(a - b) }
            .toList()
    }

    @Test
    fun `a phone lying still stops redrawing`() {
        // 在 0.1 px 里晃
        val out = run(List(120) { if (it % 2 == 0) 10f else 10.1f })
        assertEquals(1, out.size)
        assertEquals(10f, out[0].at(0), 0f)
    }

    @Test
    fun `slow drift is drawn once per visible step`() {
        // 每拍 0.05 px，120 拍走 6 px
        val out = run(List(121) { it * 0.05f })
        assertTrue("画了 ${out.size} 次", out.size in 20..40)
        // 画出来的位置离真正的位置始终差不到一档
        assertEquals(6f, out.last().at(0), VISIBLE_STEP_PIXELS)
    }

    @Test
    fun `fast motion passes every tick through`() {
        val out = run(List(60) { it * 2f })
        assertEquals(60, out.size)
        assertEquals(118f, out.last().at(0), 0f)
    }

    @Test
    fun `slowing down hands over a trajectory that stays put`() {
        val out = run(listOf(0f, 5f, 10f, 10.1f, 10.1f, 10.1f))
        // 起头一份、动着的两份、停下来的一份
        assertEquals(4, out.size)
        assertEquals(10.1f, out.last().at(0), 1e-4f)
        assertTrue(out.last().isSettled(0))
    }

    @Test
    fun `a value that appears or disappears always counts as motion`() = runTest {
        val values = listOf<Float?>(null, null, 3f, 3f, null)
        val out = values.mapIndexed { i, v -> SmoothedFrame(Trajectory.constant(v), i * TICK) }
            .asFlow()
            .visibleMotion { a, b -> if (a == null || b == null) (if (a == b) 0f else Float.POSITIVE_INFINITY) else abs(a - b) }
            .toList()
        assertEquals(null, out.first().at(0))
        assertEquals(null, out.last().at(0))
        assertTrue(out.any { it.at(0) == 3f })
    }

    @Test
    fun `the timer clock keeps whole ticks apart`() = runBlocking {
        var last = NO_FRAME
        val times = List(5) { TimerFrameClock.awaitPacedFrame(last, MIN_FRAME_INTERVAL_NANOS).also { last = it } }
        val gaps = times.zipWithNext { a, b -> b - a }
        // 一拍是 1/60 秒；机器忙、睡过头时顺延，但不会更密
        for (gap in gaps) assertTrue("两拍只隔了 $gap ns", gap >= 16_600_000L)
        assertTrue(System.nanoTime() >= last - 1_000_000L)
    }

    private companion object {
        const val TICK = 16_666_667L
    }
}
