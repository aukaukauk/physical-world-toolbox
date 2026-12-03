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
}
