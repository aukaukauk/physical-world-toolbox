package dev.toolbox.feature.noiserng

import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `chance is a fraction or a power that is not smaller`() {
        assertEquals("1/100", NoiseFormat.chance(BigInteger.valueOf(100)))
        assertEquals("1/1000000", NoiseFormat.chance(BigInteger.valueOf(1_000_000)))
        // 2^30 < 2000000001 < 2^31：写 2⁻³⁰，不能写成更小的 2⁻³¹
        assertEquals("2⁻³⁰", NoiseFormat.chance(BigInteger.valueOf(2_000_000_001)))
        assertEquals("2⁻²⁵⁶", NoiseFormat.chance(BigInteger.ONE.shiftLeft(256)))
        assertFalse(NoiseFormat.fits(BigInteger.valueOf(1_000_001)))
    }
}
