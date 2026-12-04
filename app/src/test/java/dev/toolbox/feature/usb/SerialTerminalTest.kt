package dev.toolbox.feature.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SerialTerminalTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun TerminalBuffer.text(s: String) = receive(s.toByteArray(Charsets.UTF_8), TerminalMode.TEXT)

    private fun TerminalBuffer.texts() = snapshot().map { it.text }

    @Test
    fun splitsLinesOnAnyLineEnding() {
        val b = TerminalBuffer()
        b.text("hello\r\nworld\nfoo\rbar")
        assertEquals(listOf("hello", "world", "foo", "bar"), b.texts())
        assertTrue(b.snapshot().all { it.kind == LineKind.RX })
    }

    @Test
    fun unfinishedLineContinuesWithNextChunk() {
        val b = TerminalBuffer()
        b.text("T=23.")
        b.text("41 H=4")
        b.text("8\nT=")
        assertEquals(listOf("T=23.41 H=48", "T="), b.texts())
    }

    @Test
    fun crlfSplitAcrossChunksIsOneLineBreak() {
        val b = TerminalBuffer()
        b.text("OK\r")
        b.text("\nREADY\r\n")
        assertEquals(listOf("OK", "READY"), b.texts())
    }

    @Test
    fun emptyLinesAreKept() {
        val b = TerminalBuffer()
        b.text("a\n\nb\r\n\r\nc")
        assertEquals(listOf("a", "", "b", "", "c"), b.texts())
    }

    @Test
    fun decodesUtf8SplitAcrossChunks() {
        val b = TerminalBuffer()
        val all = "温度 23℃".toByteArray(Charsets.UTF_8)
        // 在「温」的第二个字节后面切开、在「℃」中间再切一次
        b.receive(all.copyOfRange(0, 2), TerminalMode.TEXT)
        b.receive(all.copyOfRange(2, all.size - 1), TerminalMode.TEXT)
        b.receive(all.copyOfRange(all.size - 1, all.size), TerminalMode.TEXT)
        assertEquals(listOf("温度 23℃"), b.texts())
    }

    @Test
    fun badBytesAndControlCharacters() {
        val b = TerminalBuffer()
        b.receive(bytes(0x41, 0xFF, 0x42), TerminalMode.TEXT)
        b.text("\n")
        b.text("a\tb\u0007c\u0000")
        assertEquals(listOf("A�B", "a b·c·"), b.texts())
    }

    @Test
    fun hexLinesHoldEightBytesAndContinue() {
        val b = TerminalBuffer()
        b.receive(ByteArray(10) { it.toByte() }, TerminalMode.HEX)
        assertEquals(listOf("00 01 02 03 04 05 06 07", "08 09"), b.texts())
        b.receive(bytes(0x0A, 0xFF), TerminalMode.HEX)
        assertEquals(listOf("00 01 02 03 04 05 06 07", "08 09 0A FF"), b.texts())
    }

    @Test
    fun switchingModeStartsNewLine() {
        val b = TerminalBuffer()
        b.text("ab")
        b.receive(bytes(0x01, 0x02), TerminalMode.HEX)
        b.text("cd")
        assertEquals(listOf("ab", "01 02", "cd"), b.texts())
    }

    @Test
    fun sentAndInfoLinesCloseTheOpenLine() {
        val b = TerminalBuffer()
        b.text("abc")
        b.sent("> AT␍␊")
        b.text("def")
        b.info(TerminalEvent.OPENED, "115200 · 8N1")
        b.receive(bytes(0x10), TerminalMode.HEX)
        b.sent("> 01")
        b.receive(bytes(0x11), TerminalMode.HEX)
        val lines = b.snapshot()
        assertEquals(listOf("abc", "> AT␍␊", "def", "115200 · 8N1", "10", "> 01", "11"), lines.map { it.text })
        assertEquals(
            listOf(LineKind.RX, LineKind.TX, LineKind.RX, LineKind.INFO, LineKind.RX, LineKind.TX, LineKind.RX),
            lines.map { it.kind },
        )
        assertEquals(TerminalEvent.OPENED, lines[3].event)
        assertNull(lines[0].event)
    }

    @Test
    fun keepsOnlyTheNewestLines() {
        val b = TerminalBuffer(maxLines = 3)
        b.text("1\n2\n3\n4\n5")
        assertEquals(listOf("3", "4", "5"), b.texts())
        val ids = b.snapshot().map { it.id }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.distinct(), ids)
    }

    @Test
    fun clearDropsLinesAndPartialCharacters() {
        val b = TerminalBuffer()
        b.text("abc")
        b.receive(bytes(0xE6, 0xB8), TerminalMode.TEXT)
        b.clear()
        assertTrue(b.snapshot().isEmpty())
        b.text("x")
        assertEquals(listOf("x"), b.texts())
    }

    @Test
    fun idsKeepGrowingAfterClear() {
        val b = TerminalBuffer()
        b.text("a\n")
        val first = b.snapshot().single().id
        b.clear()
        b.text("b")
        assertTrue(b.snapshot().single().id > first)
    }

    @Test(expected = IllegalArgumentException::class)
    fun needsAtLeastOneLine() {
        TerminalBuffer(maxLines = 0)
    }

    // ── 发送 ──

    @Test
    fun textInputAddsLineEnding() {
        assertArrayEquals("AT\r\n".toByteArray(), TerminalInput.text("AT", LineEnding.CRLF))
        assertArrayEquals("AT\r".toByteArray(), TerminalInput.text("AT", LineEnding.CR))
        assertArrayEquals("AT\n".toByteArray(), TerminalInput.text("AT", LineEnding.LF))
        assertArrayEquals("AT".toByteArray(), TerminalInput.text("AT", LineEnding.NONE))
        assertEquals(0, TerminalInput.text("", LineEnding.NONE).size)
        assertArrayEquals(bytes(0xE4, 0xBD, 0xA0), TerminalInput.text("你", LineEnding.NONE))
    }

    @Test
    fun parsesHexInput() {
        assertArrayEquals(bytes(0x48, 0x65, 0x6C), TerminalInput.hex("48 65 6c"))
        assertArrayEquals(bytes(0x48, 0x65), TerminalInput.hex("0x48,0x65"))
        assertArrayEquals(bytes(0x48, 0x65, 0x6C), TerminalInput.hex("48656C"))
        assertArrayEquals(bytes(0x48, 0x65, 0x6C), TerminalInput.hex(" 48:65;6C "))
        assertArrayEquals(bytes(0x0D, 0x0A), TerminalInput.hex("0X0d 0a"))
        assertArrayEquals(bytes(0xFF), TerminalInput.hex("ff"))
    }

    @Test
    fun rejectsBadHexInput() {
        assertNull(TerminalInput.hex(""))
        assertNull(TerminalInput.hex("   "))
        assertNull(TerminalInput.hex("4"))
        assertNull(TerminalInput.hex("486"))
        assertNull(TerminalInput.hex("zz"))
        assertNull(TerminalInput.hex("0x"))
        assertNull(TerminalInput.hex("48 6G"))
    }

    @Test
    fun displaysSentData() {
        assertEquals("> AT␍␊", TerminalInput.display(TerminalInput.text("AT", LineEnding.CRLF), TerminalMode.TEXT, "AT", LineEnding.CRLF))
        assertEquals("> hi", TerminalInput.display("hi".toByteArray(), TerminalMode.TEXT, "hi", LineEnding.NONE))
        assertEquals("> 48 65 0A", TerminalInput.display(bytes(0x48, 0x65, 0x0A), TerminalMode.HEX, "48 65 0a", LineEnding.CRLF))
    }
}
