package dev.toolbox.ui

import dev.toolbox.core.source.RollingHistory
import dev.toolbox.ui.components.TimeSeriesBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryChartsTest {

    @Test
    fun `three-axis snapshot fills axes then magnitude, in milliseconds`() {
        val h = RollingHistory(axes = 3)
        h.add(1_000_000_000L, floatArrayOf(3f, 4f, 0f))
        h.add(1_020_000_000L, floatArrayOf(0f, 0f, 9.81f))
        val b = TimeSeriesBuffer(capacity = 8, lineCount = 4)
        b.setFrom(h.snapshot())
        assertEquals(2, b.size)
        assertEquals(1_000L, b.timeAt(0))
        assertEquals(1_020L, b.timeAt(1))
        assertEquals(4f, b.valueAt(1, 0))
        assertEquals(5f, b.valueAt(3, 0), 1e-5f)
        assertEquals(9.81f, b.valueAt(3, 1), 1e-5f)
    }

    @Test
    fun `single-axis snapshot leaves extra lines empty`() {
        val h = RollingHistory(axes = 1)
        h.add(0L, floatArrayOf(318f))
        val b = TimeSeriesBuffer(capacity = 4, lineCount = 2)
        b.setFrom(h.snapshot())
        assertEquals(318f, b.valueAt(0, 0))
        assertTrue(b.valueAt(1, 0).isNaN())
    }

    @Test
    fun `without magnitude every axis gets a line, beyond the first three`() {
        val h = RollingHistory(axes = 6)
        h.add(0L, floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))
        val b = TimeSeriesBuffer(capacity = 4, lineCount = 6)
        b.setFrom(h.snapshot(), withMagnitude = false)
        assertEquals(listOf(1f, 2f, 3f, 4f, 5f, 6f), (0 until 6).map { b.valueAt(it, 0) })
        // 缓冲的线比分量少：多出来的分量丢掉
        val small = TimeSeriesBuffer(capacity = 4, lineCount = 2)
        small.setFrom(h.snapshot(), withMagnitude = false)
        assertEquals(listOf(1f, 2f), (0 until 2).map { small.valueAt(it, 0) })
    }

    @Test
    fun `with magnitude a four-axis snapshot keeps x y z then magnitude`() {
        val h = RollingHistory(axes = 4)
        h.add(0L, floatArrayOf(3f, 4f, 0f, 0.7f))
        val b = TimeSeriesBuffer(capacity = 4, lineCount = 4)
        b.setFrom(h.snapshot(), withMagnitude = true)
        assertEquals(listOf(3f, 4f, 0f, 5f), (0 until 4).map { b.valueAt(it, 0) })
    }

    @Test
    fun `picked axes go in the given order, missing ones are NaN`() {
        val h = RollingHistory(axes = 5)
        h.add(0L, floatArrayOf(0.1f, 0.2f, 0.3f, 0.9f, 7f))
        val quaternion = TimeSeriesBuffer(capacity = 4, lineCount = 4)
        quaternion.setFrom(h.snapshot(), axes = listOf(0, 1, 2, 3))
        assertEquals(listOf(0.1f, 0.2f, 0.3f, 0.9f), (0 until 4).map { quaternion.valueAt(it, 0) })

        val channel = TimeSeriesBuffer(capacity = 4, lineCount = 1)
        channel.setFrom(h.snapshot(), axes = listOf(4))
        assertEquals(7f, channel.valueAt(0, 0))

        val beyond = TimeSeriesBuffer(capacity = 4, lineCount = 2)
        beyond.setFrom(h.snapshot(), axes = listOf(9, 1))
        assertTrue(beyond.valueAt(0, 0).isNaN())
        assertEquals(0.2f, beyond.valueAt(1, 0))
    }

    @Test
    fun `picked axes can be followed by the magnitude`() {
        val h = RollingHistory(axes = 3)
        h.add(0L, floatArrayOf(3f, 4f, 0f))
        val b = TimeSeriesBuffer(capacity = 4, lineCount = 2)
        b.setFrom(h.snapshot(), axes = listOf(2), withMagnitude = true)
        assertEquals(0f, b.valueAt(0, 0))
        assertEquals(5f, b.valueAt(1, 0), 1e-5f)
    }

    @Test
    fun `buffers hold up to sixteen lines for raw vendor arrays`() {
        val b = TimeSeriesBuffer(capacity = 2, lineCount = TimeSeriesBuffer.MAX_LINES)
        assertEquals(16, b.lineCount)
    }
}
