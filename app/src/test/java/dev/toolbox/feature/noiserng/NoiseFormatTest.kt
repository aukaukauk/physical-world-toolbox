package dev.toolbox.feature.noiserng

import org.junit.Assert.assertEquals
import org.junit.Test

class NoiseFormatTest {

    @Test
    fun `integers use the real minus sign`() {
        assertEquals("−5", NoiseFormat.signed(-5))
        assertEquals("−10 – 7", NoiseFormat.range(-10, 7))
        assertEquals("3  −1  8", NoiseFormat.integers(listOf(3, -1, 8)))
    }

    @Test
    fun `hex is grouped for display and plain for copying`() {
        val bytes = listOf(0x3f, 0x9a, 0x2c, 0x10, 0x0b, 0x77).map { it.toLong() }
        assertEquals("3f9a2c10 0b77", NoiseFormat.hexGroups(bytes))
        assertEquals("3f9a2c100b77", NoiseFormat.hex(bytes))
        assertEquals("3f9a2c10…", NoiseFormat.hexShort(bytes))
        assertEquals(71, NoiseFormat.hexGroups(List(32) { 0xABL }).length)
    }

    @Test
    fun `history never holds a whole password`() {
        val text = NoiseFormat.password(PasswordCharset.DIGITS, listOf(1, 2, 3, 4, 5, 6))
        assertEquals("123456", text)
        assertEquals("1234…", NoiseFormat.passwordShort(text))
    }
}
