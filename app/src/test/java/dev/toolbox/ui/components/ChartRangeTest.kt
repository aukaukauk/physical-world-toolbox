package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class ChartRangeTest {

    private val base = ChartRange.Fixed(-120f, -70f)

    private fun widened(vararg values: Float) = base.widenedFor(values.mapIndexed { i, v -> SeriesPoint(i.toLong(), v) }, step = 5f)

    @Test
    fun `stays put while the points fit`() {
        assertEquals(base, widened())
        assertEquals(base, widened(-97f, Float.NaN))
    }

    @Test
    fun `widens in whole steps on the side that overflows`() {
        assertEquals(ChartRange.Fixed(-125f, -70f), widened(-121f))
        assertEquals(ChartRange.Fixed(-120f, -65f), widened(-66f))
    }
}
