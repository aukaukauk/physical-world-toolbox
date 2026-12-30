package dev.toolbox.ui.components

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartAxisTest {

    @Test
    fun `irregular gaps use elapsed time and ties favor the earlier sample`() {
        val data = TimeSeriesBuffer(capacity = 6, lineCount = 2)
        data.add(0L, 2f)
        data.add(999L, Float.NaN)
        data.add(1000L, floatArrayOf(Float.NaN, 12f))
        assertEquals(2, nearestIndex(data, 999L))
        assertEquals(0, nearestIndex(data, 500L))
        data.add(1001L, Float.NaN)
        data.add(1002L, Float.NaN)
        data.add(4000L, 4f)
        assertEquals(2, nearestIndex(data, 1002L))
        assertEquals(5, nearestIndex(data, 3999L))
        data.add(4100L, Float.NaN)
        assertEquals(1, nearestIndex(data, 0L))
        assertEquals(4, nearestIndex(data, Long.MAX_VALUE))
    }

    @Test
    fun `shared label buffers keep stable order across frames`() {
        val order = IntArray(4)
        val out = FloatArray(4)
        val values = floatArrayOf(19f, 18f, 20f, 18f)
        repeat(50) { frame ->
            values[2] = (frame % 21).toFloat()
            val expected = spreadLabels(values, 12f, 0f, 100f)
            val actual = spreadLabels(values, 12f, 0f, 100f, order, out)
            assertArrayEquals(expected, actual, 0f)
            assertEquals(values.indices.sortedBy { values[it] }, order.toList())
        }
    }

    private fun ticks(lo: Float, hi: Float) = AxisTicks.of(lo, hi).let { t -> t.values.map { tickText(it, t.step) } }

    @Test
    fun `ticks fall on round numbers`() {
        assertEquals(listOf("−5", "0", "5", "10", "15"), ticks(-5f, 15f))
        assertEquals(listOf("−1.0", "−0.5", "0.0", "0.5", "1.0"), ticks(-1f, 1f))
        assertEquals(listOf("1012.5", "1013.0", "1013.5", "1014.0"), ticks(1012.3f, 1014.2f))
        assertEquals(listOf("0", "20k", "40k", "60k"), ticks(0f, 66_000f))
        assertEquals(emptyList<String>(), ticks(1f, 1f))
        assertEquals(emptyList<String>(), ticks(Float.NaN, 1f))
    }

    @Test
    fun `steps are one, two, two and a half or five`() {
        assertEquals(1f, niceStep(0.9f), 0f)
        assertEquals(2.5f, niceStep(2.2f), 0f)
        assertEquals(50f, niceStep(31f), 0f)
        assertEquals(0.02f, niceStep(0.013f), 1e-6f)
        assertEquals(1f, niceStep(0f), 0f)
    }

    @Test
    fun `end labels keep apart and stay inside`() {
        assertArrayEquals(floatArrayOf(10f, 50f), spreadLabels(floatArrayOf(10f, 50f), 14f, 0f, 100f), 0f)
        assertArrayEquals(floatArrayOf(24f, 10f, 38f), spreadLabels(floatArrayOf(12f, 10f, 13f), 14f, 0f, 100f), 0f)
        // 挤在底边时往上让
        assertArrayEquals(floatArrayOf(86f, 100f), spreadLabels(floatArrayOf(98f, 99f), 14f, 0f, 100f), 0f)
    }

    @Test
    fun `a range that is at least so wide only opens where the data goes`() {
        val range = ChartRange.AtLeast(-95f, -30f, padding = 0f)
        assertEquals(-95f to -30f, resolveRange(range, -70f, -50f))
        assertEquals(-95f to -28f, resolveRange(range, -40f, -28f))
        assertEquals(-97f to -30f, resolveRange(range, -97f, -60f))
        // 还没有数据时照样有纵轴
        assertEquals(-95f to -30f, resolveRange(range, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY))
        val padded = resolveRange(ChartRange.AtLeast(0f, 100f, padding = 0.2f), 5f, 200f)!!
        assertEquals(0f, padded.first, 0f)
        assertEquals(240f, padded.second, 1e-3f)
    }

    @Test
    fun `holding picks the closest sample that has a value`() {
        val data = TimeSeriesBuffer(capacity = 8, lineCount = 2)
        assertEquals(ChartHold.NONE, nearestIndex(data, 5))
        data.add(0, floatArrayOf(1f, 1f))
        data.add(100, floatArrayOf(Float.NaN, Float.NaN))
        data.add(200, floatArrayOf(Float.NaN, 2f))
        assertEquals(0, nearestIndex(data, -50))
        assertEquals(0, nearestIndex(data, 40))
        assertEquals(2, nearestIndex(data, 160))
        assertEquals(2, nearestIndex(data, 900))
    }

    @Test
    fun `a constant reading of any size still has room above and below`() {
        for (v in listOf(0f, 0.5f, 100f, -100f, 1013.25f, 4.2e9f)) {
            val (lo, hi) = resolveRange(ChartRange.Auto(), v, v)!!
            assertTrue("$v $lo $hi", lo < v && v < hi)
        }
    }
}
