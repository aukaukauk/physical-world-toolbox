package dev.toolbox.feature.gmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeakRowsTest {

    private val written = mutableListOf<Pair<Double, Long>>()
    private val rows = PeakRows { row, nanos -> written += row[GMeterRecording.TOTAL] to nanos }

    private fun feed(stepNanos: Long, vararg totals: Double) =
        totals.forEachIndexed { i, total -> rows.add(i * stepNanos) { it.fill(total) } }

    @Test
    fun `只占一条读数的尖峰录得到`() {
        feed(5_000_000, 1.0, 1.0, 1.0, 6.0, 1.0, 1.0, 1.0)
        assertEquals(6.0, written.maxOf { it.first }, 0.0)
    }

    @Test
    fun `失重的尖峰也算`() {
        feed(5_000_000, 1.0, 0.0, 1.0, 1.1, 1.0)
        assertTrue(written.any { it.first == 0.0 })
    }

    @Test
    fun `时刻只往后走，每秒不超过一百行`() {
        feed(4_810_000, *DoubleArray(400) { if (it % 7 == 0) 2.0 else 1.0 })
        assertTrue(written.zipWithNext().all { (a, b) -> b.second > a.second })
        assertTrue(written.size <= 400 * 4.81 / 10 + 1)
    }

    @Test
    fun `没有值的读数不盖掉有值的`() {
        feed(5_000_000, 1.0, 1.0, Double.NaN)
        assertEquals(1.0, written.last().first, 0.0)
    }

    @Test
    fun `重新开始不带上一次留下的`() {
        feed(5_000_000, 1.0, 9.0)
        rows.reset()
        rows.add(1_000_000_000) { it.fill(1.0) }
        assertEquals(1.0 to 1_000_000_000L, written.last())
    }
}
