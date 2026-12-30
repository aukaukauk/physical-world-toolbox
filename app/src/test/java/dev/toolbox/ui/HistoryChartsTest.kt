package dev.toolbox.ui

import dev.toolbox.core.source.RollingHistory
import dev.toolbox.ui.components.TimeSeriesBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryChartsTest {

    @Test
    fun `snapshot times become milliseconds`() {
        val h = RollingHistory(axes = 1)
        h.add(1_000_000_000L, floatArrayOf(3f))
        h.add(1_020_000_000L, floatArrayOf(9.81f))
        val b = TimeSeriesBuffer(capacity = 8)
        b.setFrom(h.snapshot(), axes = listOf(0))
        assertEquals(listOf(1_000L, 1_020L), (0 until b.size).map { b.timeAt(it) })
        assertEquals(listOf(3f, 9.81f), (0 until b.size).map { b.valueAt(0, it) })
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

        val beyond = TimeSeriesBuffer(capacity = 4, lineCount = 3)
        beyond.setFrom(h.snapshot(), axes = listOf(9, 1))
        assertTrue(beyond.valueAt(0, 0).isNaN())
        assertEquals(0.2f, beyond.valueAt(1, 0))
        assertTrue(beyond.valueAt(2, 0).isNaN())

        // 缓冲的线比挑的分量少：多出来的丢掉
        val small = TimeSeriesBuffer(capacity = 4, lineCount = 2)
        small.setFrom(h.snapshot(), axes = listOf(0, 1, 2))
        assertEquals(listOf(0.1f, 0.2f), (0 until 2).map { small.valueAt(it, 0) })
    }

    @Test
    fun `buffers hold long raw vendor arrays`() {
        val b = TimeSeriesBuffer(capacity = 2, lineCount = TimeSeriesBuffer.MAX_LINES)
        assertEquals(64, b.lineCount)
    }
}
