package dev.toolbox.feature.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuckyScriptTest {

    private fun op(line: String) = parseDuckyLine(line).op
    private fun press(line: String) = (op(line) as DuckyOp.Press).stroke

    @Test
    fun `both line endings and indentation are accepted`() {
        val lines = parseDucky("\uFEFFREM hi\r\n\r\n\tDELAY 500\nENTER\n\n")
        assertEquals(listOf("REM hi", "", "DELAY 500", "ENTER"), lines.map { it.source })
        assertEquals(DuckyOp.Note, lines[0].op)
        assertEquals(DuckyOp.Note, lines[1].op)
        assertEquals(DuckyOp.Delay(500), lines[2].op)
    }

    @Test
    fun `text keeps its own spaces`() {
        assertEquals(DuckyOp.Type("  a b ", enter = false), op("STRING   a b "))
        assertEquals(DuckyOp.Type("x", enter = true), op("STRINGLN x"))
        assertEquals(DuckyOp.Type("", enter = true), op("STRINGLN"))
    }

    @Test
    fun `text that cannot be typed is marked`() {
        assertTrue(parseDuckyLine("STRING 你好 a").partial)
        assertTrue(parseDuckyLine("ALTSTRING é").partial)
        assertFalse(parseDuckyLine("STRING plain").partial)
    }

    @Test
    fun `modifiers join with spaces or dashes`() {
        val all = MODIFIER_LEFT_CTRL or MODIFIER_LEFT_ALT
        assertEquals(Keystroke(all, 0x4C), press("CTRL ALT DELETE"))
        assertEquals(Keystroke(all, 0x4C), press("CTRL-ALT DELETE"))
        assertEquals(Keystroke(all, 0x4C), press("CONTROL-ALT-DELETE"))
        assertEquals(Keystroke(MODIFIER_LEFT_GUI, 0), press("GUI"))
        assertEquals(Keystroke(MODIFIER_LEFT_CTRL, 0x2D), press("CTRL -"))
        assertEquals(Keystroke(MODIFIER_LEFT_ALT, 0x3D), press("ALT F4"))
    }

    @Test
    fun `letters in a combination ignore case`() {
        assertEquals(press("GUI r"), press("WINDOWS R"))
        assertEquals(Keystroke(MODIFIER_LEFT_GUI, 0x15), press("GUI R"))
    }

    @Test
    fun `function keys reach twenty four within the descriptor`() {
        assertEquals(0x3A, press("F1").usage)
        assertEquals(0x45, press("F12").usage)
        assertEquals(0x68, press("F13").usage)
        assertEquals(0x73, press("F24").usage)
        assertEquals(DuckyOp.Unknown, op("F25"))
    }

    @Test
    fun `delays and repeats need a number`() {
        assertEquals(DuckyOp.DefaultDelay(20), op("DEFAULTDELAY 20"))
        assertEquals(DuckyOp.StringDelay(30, once = true), op("STRING_DELAY 30"))
        assertEquals(DuckyOp.StringDelay(30, once = false), op("DEFAULT_STRING_DELAY 30"))
        assertEquals(DuckyOp.Repeat(3), op("REPEAT 3"))
        for (bad in listOf("DELAY", "DELAY x", "DELAY -5", "REPEAT 1.5", "DELAY 99999999999")) assertEquals(bad, DuckyOp.Unknown, op(bad))
    }

    @Test
    fun `mouse media and special commands`() {
        assertEquals(DuckyOp.Click(MOUSE_LEFT), op("LEFT_CLICK"))
        assertEquals(DuckyOp.Move(-200, 15), op("MOUSEMOVE -200 15"))
        assertEquals(DuckyOp.Scroll(-3), op("MOUSE_SCROLL -3"))
        assertEquals(DuckyOp.Media(0xE9), op("MEDIA VOLUME_UP"))
        assertEquals(DuckyOp.AltCodes(listOf("0233")), op("ALTCHAR 0233"))
        assertEquals(DuckyOp.AltCodes(listOf("65", "33")), op("ALTSTRING A!"))
        assertEquals(DuckyOp.SysRq(Keystroke(0, 0x05)), op("SYSRQ b"))
        assertEquals(DuckyOp.WaitForButton, op("WAIT_FOR_BUTTON_PRESS"))
        assertEquals(DuckyOp.Hold(HeldKey(Keystroke(MODIFIER_LEFT_SHIFT, 0))), op("HOLD SHIFT"))
        assertEquals(DuckyOp.Release(HeldKey(button = MOUSE_RIGHT)), op("RELEASE RIGHTCLICK"))
        assertEquals(DuckyOp.Unknown, op("MOUSEMOVE 5"))
        assertEquals(DuckyOp.Unknown, op("MEDIA NOPE"))
    }

    @Test
    fun `identity lines are skipped and do not block running`() {
        val lines = parseDucky("ID 1234:abcd Maker:Thing\nGUI l")
        assertEquals(DuckyOp.Skipped, lines[0].op)
        assertTrue(canRun(lines))
        assertFalse(canRun(lines.take(1)))
    }

    @Test
    fun `anything unknown stops the whole script`() {
        // 后面的缩进内容本该有条件地执行，照着跑会做错事
        val lines = parseDucky("DELAY 10\nIF (\$A == 1) THEN\n  ENTER\nEND_IF")
        assertEquals(1, firstUnknown(lines))
        assertFalse(canRun(lines))
        assertNull(firstUnknown(parseDucky("ENTER")))
        for (bad in listOf("delay 500", "a", "ENTER x", "CTRL FOO", "GUI 中")) assertEquals(bad, DuckyOp.Unknown, op(bad))
    }

    @Test
    fun `a single shortcut is its own caption`() {
        assertEquals("GUI l", singleAction(parseDucky("REM lock\nGUI l")))
        assertNull(singleAction(parseDucky("GUI r\nENTER")))
        assertNull(singleAction(parseDucky("STRING x")))
    }
}
