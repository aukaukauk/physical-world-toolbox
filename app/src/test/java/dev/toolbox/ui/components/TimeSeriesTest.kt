package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeSeriesTest {
    @Test
    fun `a flat channel has distinct bounds even when a unit step is less than a float ulp`() {
        for (v in listOf(-1e20f, -512f, 16f, 1000f, 99000f, -Float.MAX_VALUE, Float.MAX_VALUE)) {
            val (a, b) = resolveRange(ChartRange.Auto(0f, padding = 0f), v, v)!!
            assertTrue(a.isFinite() && b.isFinite() && a < b && v in a..b)
            val plot = PlotMapping(0, 1000, 0f, 100f, a, b, 5f, 105f)
            assertTrue(plot.y(v).isFinite())
            if (kotlin.math.abs(v) < Float.MAX_VALUE) assertEquals(55f, plot.y(v), 0f)
        }
    }

    @Test
    fun `four values leave no old data in extra channels`() {
        val a = TimeSeriesBuffer(1, 6)
        a.add(0L, FloatArray(6) { 44f })
        a.add(1L, 1f, 2f, 3f, 4f)
        assertTrue(a.valueAt(4, 0).isNaN() && a.valueAt(5, 0).isNaN())
    }


    @Test
    fun `ring buffer keeps the newest samples in order`() {
        val b = TimeSeriesBuffer(capacity = 3)
        assertTrue(b.isEmpty)
        assertNull(b.latestTime)
        for (t in 1L..5L) b.add(t * 10, t.toFloat())
        assertFalse(b.isEmpty)
        assertEquals(3, b.size)
        assertEquals(listOf(30L, 40L, 50L), (0 until b.size).map { b.timeAt(it) })
        assertEquals(listOf(3f, 4f, 5f), (0 until b.size).map { b.valueAt(0, it) })
        assertEquals(50L, b.latestTime)
    }

    @Test
    fun `missing lines are filled with NaN and version advances`() {
        val b = TimeSeriesBuffer(capacity = 4, lineCount = 4)
        val v0 = b.version
        b.add(0L, 1f, 2f, 3f)
        assertTrue(b.version != v0)
        assertEquals(3f, b.valueAt(2, 0))
        assertTrue(b.valueAt(3, 0).isNaN())
        b.add(1L, floatArrayOf(9f))
        assertTrue(b.valueAt(1, 1).isNaN())
        b.clear()
        assertTrue(b.isEmpty)
        assertEquals(0, b.size)
    }

    @Test
    fun `of spreads samples evenly over the span`() {
        val b = TimeSeriesBuffer.of(10_000, listOf(1f, 2f, 3f), listOf(4f, 5f))
        assertEquals(listOf(0L, 5_000L, 10_000L), (0 until b.size).map { b.timeAt(it) })
        assertTrue(b.valueAt(1, 2).isNaN())
    }

    @Test
    fun `replaceAll keeps the newest samples and bumps version once`() {
        val b = TimeSeriesBuffer(capacity = 3, lineCount = 2)
        b.add(0L, 99f)
        val v0 = b.version
        b.replaceAll(5, { it * 10L }, { line, i -> if (line == 0) i.toFloat() else Float.NaN })
        assertEquals(v0 + 1, b.version)
        assertEquals(listOf(20L, 30L, 40L), (0 until b.size).map { b.timeAt(it) })
        assertEquals(listOf(2f, 3f, 4f), (0 until b.size).map { b.valueAt(0, it) })
        assertTrue(b.valueAt(1, 0).isNaN())
        // 新样本接在后面，环形写入照常
        b.add(50L, 5f)
        assertEquals(listOf(30L, 40L, 50L), (0 until b.size).map { b.timeAt(it) })
        b.replaceAll(0, { 0L }, { _, _ -> 0f })
        assertTrue(b.isEmpty)
    }

    @Test(expected = IndexOutOfBoundsException::class)
    fun `reading past the end throws`() {
        TimeSeriesBuffer(2).valueAt(0, 0)
    }

    @Test
    fun `fixed range is used as is`() {
        assertEquals(-4f to 12f, resolveRange(ChartRange.Fixed(-4f, 12f), Float.NaN, Float.NaN))
        assertNull(resolveRange(ChartRange.Fixed(1f, 1f), 0f, 0f))
    }

    @Test
    fun `auto range pads, honours min span, zero and reference lines`() {
        assertNull(resolveRange(ChartRange.Auto(), Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY))
        val (lo, hi) = resolveRange(ChartRange.Auto(padding = 0.1f), 0f, 10f)!!
        assertEquals(-1f, lo, 1e-4f)
        assertEquals(11f, hi, 1e-4f)
        // 读数几乎不变：至少 0.5 的范围，以数据为中心
        val (lo2, hi2) = resolveRange(ChartRange.Auto(minSpan = 0.5f, padding = 0f), 1013.2f, 1013.2f)!!
        assertEquals(1012.95f, lo2, 1e-3f)
        assertEquals(1013.45f, hi2, 1e-3f)
        val (lo3, _) = resolveRange(ChartRange.Auto(includeZero = true, padding = 0f), 5f, 9f)!!
        assertEquals(0f, lo3, 0f)
        val (_, hi4) = resolveRange(ChartRange.Auto(padding = 0f), 0f, 1f, references = listOf(9.81f))!!
        assertEquals(9.81f, hi4, 1e-4f)
    }

    @Test
    fun `sparkline maps max to top and flat data to the middle`() {
        assertEquals(3f, sparkY(10f, 0f, 10f, 3f, 21f), 1e-4f)
        assertEquals(21f, sparkY(0f, 0f, 10f, 3f, 21f), 1e-4f)
        assertEquals(12f, sparkY(5f, 5f, 5f, 3f, 21f), 1e-4f)
        assertTrue(sparkY(Float.NaN, 0f, 1f, 3f, 21f).isNaN())
    }
}
