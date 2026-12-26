package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LeadingCellWidthTest {

    @Test
    fun `fully shown rows are split evenly and hidden ones give their room away`() {
        assertEquals(100, leadingCellWidth(total = 320, gap = 10, count = 3, share = 1f))
        assertEquals(155, leadingCellWidth(total = 320, gap = 10, count = 3, share = 0f))
        // 和本来就只有两格时一样宽
        assertEquals(leadingCellWidth(320, 10, 2, 1f), leadingCellWidth(320, 10, 3, 0f))
        assertEquals(320, leadingCellWidth(320, 10, 1, 0f))
    }

    @Test
    fun `cells narrow steadily while the last one comes in`() {
        val widths = (0..100).map { leadingCellWidth(1_080, 27, 3, it / 100f) }
        assertTrue(widths.zipWithNext().all { (a, b) -> b <= a && a - b <= 3 })
        assertEquals(leadingCellWidth(1_080, 27, 3, 1f), widths.last())
    }
}
