package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyValueGridTest {

    @Test
    fun `narrow items fill rows of the given width`() {
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4)), keyValueRows(List(5) { false }, columns = 3))
        assertEquals(listOf(listOf(0, 1), listOf(2)), keyValueRows(List(3) { false }, columns = 2))
        assertEquals(emptyList<List<Int>>(), keyValueRows(emptyList(), columns = 3))
    }

    @Test
    fun `wide items take a whole row`() {
        // 宽项放在前面：数据源页的型号、厂商
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2, 3, 4), listOf(5, 6)),
            keyValueRows(listOf(true, true, false, false, false, false, false), columns = 3),
        )
    }

    @Test
    fun `a wide item in the middle ends the row before it`() {
        assertEquals(
            listOf(listOf(0, 1), listOf(2), listOf(3)),
            keyValueRows(listOf(false, false, true, false), columns = 3),
        )
    }

    @Test
    fun `zero columns falls back to one per row`() {
        assertEquals(listOf(listOf(0), listOf(1)), keyValueRows(listOf(false, false), columns = 0))
    }
}
