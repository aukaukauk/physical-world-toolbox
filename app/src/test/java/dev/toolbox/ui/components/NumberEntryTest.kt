package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberEntryTest {
    private val hz = NumberEntry("440.0", maxDecimals = 1)

    private fun NumberEntry.type(keys: String): NumberEntry = keys.fold(this) { entry, key ->
        when (key) {
            '.' -> entry.dot()
            '<' -> entry.back()
            else -> entry.digit(key.digitToInt())
        }
    }

    @Test
    fun `the first digit replaces the whole value`() {
        assertTrue(hz.fresh)
        val next = hz.digit(5)
        assertEquals("5", next.text)
        assertFalse(next.fresh)
        assertEquals("523", hz.type("523").text)
    }

    @Test
    fun `delete clears a fresh value and then removes one character at a time`() {
        assertEquals("", hz.back().text)
        assertFalse(hz.back().fresh)
        assertEquals("52", hz.type("523<").text)
        assertEquals("", hz.type("5<<<").text)
    }

    @Test
    fun `only one decimal point and no more decimals than allowed`() {
        assertEquals("261.6", hz.type("261.63").text)
        assertEquals("261.6", hz.type("261..6").text)
        assertEquals("0.", hz.dot().text)
        assertEquals("0.5", hz.type(".5").text)
    }

    @Test
    fun `integers ignore the decimal point`() {
        val bpm = NumberEntry("120")
        assertEquals(bpm, bpm.dot())
        assertEquals("96", bpm.type("9.6").text)
    }

    @Test
    fun `a leading zero is replaced by the next digit`() {
        assertEquals("5", hz.type("05").text)
        assertEquals("0", hz.type("00").text)
        assertEquals("0.5", hz.type("0.5").text)
    }

    @Test
    fun `stops at the maximum length`() {
        assertEquals("20000.0", hz.type("20000.05").text)
        assertEquals("1234567", hz.type("12345678").text)
        // 小数点本身算一个字符
        assertEquals("123456.", hz.type("123456.").text)
        assertEquals("1234567", hz.type("1234567.").text)
    }

    @Test
    fun `ignored keys keep the value selected`() {
        val bpm = NumberEntry("120")
        assertTrue(bpm.dot().fresh)
    }
}
