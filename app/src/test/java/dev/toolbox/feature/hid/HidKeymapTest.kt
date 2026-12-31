package dev.toolbox.feature.hid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HidKeymapTest {

    @Test
    fun `letters digits and whitespace`() {
        assertEquals(Keystroke(0, 0x04), asciiKeystroke('a'))
        assertEquals(Keystroke(0, 0x1D), asciiKeystroke('z'))
        assertEquals(Keystroke(MODIFIER_LEFT_SHIFT, 0x04), asciiKeystroke('A'))
        assertEquals(Keystroke(0, 0x1E), asciiKeystroke('1'))
        assertEquals(Keystroke(0, 0x26), asciiKeystroke('9'))
        assertEquals(Keystroke(0, 0x27), asciiKeystroke('0'))
        assertEquals(Keystroke(0, 0x2C), asciiKeystroke(' '))
        assertEquals(Keystroke(0, 0x28), asciiKeystroke('\n'))
        assertEquals(Keystroke(0, 0x2B), asciiKeystroke('\t'))
    }

    @Test
    fun `symbols on the us layout`() {
        assertEquals(Keystroke(MODIFIER_LEFT_SHIFT, 0x1E), asciiKeystroke('!'))
        assertEquals(Keystroke(MODIFIER_LEFT_SHIFT, 0x27), asciiKeystroke(')'))
        assertEquals(Keystroke(MODIFIER_LEFT_SHIFT, 0x38), asciiKeystroke('?'))
        assertEquals(Keystroke(MODIFIER_LEFT_SHIFT, 0x35), asciiKeystroke('~'))
        assertEquals(Keystroke(0, 0x2D), asciiKeystroke('-'))
        assertEquals(Keystroke(0, 0x31), asciiKeystroke('\\'))
        assertEquals(Keystroke(0, 0x34), asciiKeystroke('\''))
        assertEquals(Keystroke(MODIFIER_LEFT_SHIFT, 0x34), asciiKeystroke('"'))
        assertEquals(Keystroke(0, HidKeys.PERIOD), asciiKeystroke('.'))
    }

    @Test
    fun `characters that cannot be typed`() {
        assertNull(asciiKeystroke('中'))
        assertNull(asciiKeystroke('\u007F'))
        assertNull(asciiKeystroke('\u0000'))
        assertNull(asciiKeystroke('\r'))
        assertNull(asciiKeystroke('é'))
    }

    @Test
    fun `all 95 printable ascii characters map to distinct keystrokes`() {
        val strokes = (0x20..0x7E).map { c -> assertNotNull("$c", asciiKeystroke(c.toChar())); asciiKeystroke(c.toChar())!! }
        assertEquals(95, strokes.size)
        assertEquals(95, strokes.toSet().size)
        // 只用左 Shift，不带别的修饰键
        strokes.forEach { assertEquals(0, it.modifiers and MODIFIER_LEFT_SHIFT.inv()) }
    }

    @Test
    fun `typing reports press and release each character`() {
        val reports = typingReports("Hi")
        assertEquals(4, reports.size)
        assertArrayEquals(keyboardReport(MODIFIER_LEFT_SHIFT, 0x0B), reports[0])
        assertArrayEquals(ByteArray(KEYBOARD_REPORT_SIZE), reports[1])
        assertArrayEquals(keyboardReport(0, 0x0C), reports[2])
        assertArrayEquals(ByteArray(KEYBOARD_REPORT_SIZE), reports[3])
    }

    @Test
    fun `untypeable characters are skipped and counted out`() {
        assertEquals(4, typingReports("a中b").size)
        assertEquals(2, typeableCount("a中b"))
        assertEquals(0, typeableCount(""))
    }
}

/** 一段文字要发的全部键盘报告，每个字符一按一松；发不了的字符跳过。 */
internal fun typingReports(text: String): List<ByteArray> =
    text.mapNotNull(::asciiKeystroke).flatMap(::keystrokeReports)

/** 一次按键的两条键盘报告：按下、松开。 */
private fun keystrokeReports(stroke: Keystroke): List<ByteArray> =
    listOf(keyboardReport(stroke.modifiers, stroke.usage), keyboardReport(0, 0))
