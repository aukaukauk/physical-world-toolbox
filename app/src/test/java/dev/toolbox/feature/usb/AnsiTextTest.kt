package dev.toolbox.feature.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 终端颜色代码、颜色表和排版列数。 */
class AnsiTextTest {

    private fun style(vararg params: String) = AnsiStyle().apply { params.forEach(::apply) }.color

    @Test
    fun `reads every way of writing a color`() {
        assertEquals(AnsiColors.indexed(1), style("31"))
        assertEquals(AnsiColors.indexed(9), style("91"))
        assertEquals(AnsiColors.indexed(9), style("1;31"))
        assertEquals(0x123456, style("38;2;18;52;86"))
        assertEquals(0x123456, style("38:2::18:52:86"))
        assertEquals(AnsiColors.indexed(200), style("38;5;200"))
    }

    @Test
    fun `resets to the default color`() {
        assertEquals(AnsiStyle.NONE, style("31", "0"))
        assertEquals(AnsiStyle.NONE, style("31", ""))
        assertEquals(AnsiStyle.NONE, style("31", "39"))
        assertEquals(AnsiStyle.NONE, style("4"))
    }

    @Test
    fun `background colors are skipped without shifting the rest`() {
        assertEquals(AnsiColors.indexed(2), style("48;5;31;32"))
        assertEquals(AnsiColors.indexed(2), style("48;2;1;2;3;32"))
        assertEquals(AnsiStyle.NONE, style("44"))
    }

    @Test
    fun `broken parameters change nothing`() {
        assertEquals(AnsiStyle.NONE, style("38;5"))
        assertEquals(AnsiStyle.NONE, style("38;2;300;0;0"))
        assertEquals(AnsiStyle.NONE, style("?25"))
    }

    @Test
    fun `the 256 color table`() {
        assertEquals(0x000000, AnsiColors.indexed(16))
        assertEquals(0xFF0000, AnsiColors.indexed(196))
        assertEquals(0xFFFFFF, AnsiColors.indexed(231))
        assertEquals(0x080808, AnsiColors.indexed(232))
        assertEquals(0xEEEEEE, AnsiColors.indexed(255))
    }

    @Test
    fun `every color stays readable on the terminal ground`() {
        for (ground in listOf(0x41517C, 0x2F3D66)) {
            for (n in 0..255) {
                val shown = AnsiColors.readable(AnsiColors.indexed(n), ground)
                assertTrue("$n", AnsiColors.contrast(AnsiColors.luminance(shown), AnsiColors.luminance(ground)) >= AnsiColors.MIN_CONTRAST)
            }
            assertEquals(0xFF8200, AnsiColors.readable(0xFF8200, ground))
        }
    }

    @Test
    fun `columns grow in steps up to eighty`() {
        assertEquals(41, TerminalFit.columns(0, 41))
        assertEquals(41, TerminalFit.columns(41, 41))
        assertEquals(48, TerminalFit.columns(42, 41))
        assertEquals(56, TerminalFit.columns(55, 41))
        assertEquals(80, TerminalFit.columns(300, 41))
        assertEquals(90, TerminalFit.columns(300, 90))
    }

    @Test
    fun `the font shrinks to the first step that fits`() {
        // 从 1 倍起一档一档往下试的写法
        fun walked(fits: (Float) -> Boolean): Float {
            var scale = 1f
            while (scale > 0.2f && !fits(scale)) scale -= 0.01f
            return scale
        }
        for (limit in 0..120) {
            val fits = { scale: Float -> scale <= limit / 100f }
            assertEquals("$limit", walked(fits), TerminalFit.scale(fits), 0f)
        }
    }

    @Test
    fun `wide characters take two columns`() {
        assertEquals(3, TerminalFit.width("abc   "))
        assertEquals(6, TerminalFit.width("温度 1"))
        assertEquals(0, TerminalFit.width(""))
    }
}
