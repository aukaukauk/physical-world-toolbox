package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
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

    @Test
    fun `large font scales default to two columns`() {
        assertEquals(3, KeyValueLayout.defaultColumns(0.85f))
        assertEquals(3, KeyValueLayout.defaultColumns(1.0f))
        assertEquals(3, KeyValueLayout.defaultColumns(1.29f))
        assertEquals(2, KeyValueLayout.defaultColumns(1.3f))
        assertEquals(2, KeyValueLayout.defaultColumns(1.5f))
        assertEquals(2, KeyValueLayout.defaultColumns(2.0f))
    }

    @Test
    fun `a slash before a letter or digit is glued to it`() {
        assertEquals("\u00B11.4\u00A0km/\u2060h", KeyValueText.glueSlashes("\u00B11.4\u00A0km/h"))
        assertEquals("\u00B178.5\u00A0m/\u2060s\u00B2", KeyValueText.glueSlashes("\u00B178.5\u00A0m/s\u00B2"))
        assertEquals("WPA2/\u2060WPA3", KeyValueText.glueSlashes("WPA2/WPA3"))
        assertEquals("1/\u20604/\u20608", KeyValueText.glueSlashes("1/4/8"))
    }

    @Test
    fun `a slash before a space or at the end stays breakable`() {
        assertEquals("3 / 8", KeyValueText.glueSlashes("3 / 8"))
        assertEquals("a/", KeyValueText.glueSlashes("a/"))
        // 已经连好的不再插第二个
        assertEquals("km/\u2060h", KeyValueText.glueSlashes("km/\u2060h"))
    }

    @Test
    fun `text without anything to glue is returned as the same object`() {
        val plain = "200\u00A0Hz"
        assertSame(plain, KeyValueText.glueSlashes(plain))
        val spaced = "3 / 8"
        assertSame(spaced, KeyValueText.glueSlashes(spaced))
        val empty = ""
        assertSame(empty, KeyValueText.glueSlashes(empty))
    }
}
