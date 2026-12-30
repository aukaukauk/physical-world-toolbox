package dev.toolbox.feature.usb

import java.util.Locale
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
    fun splitCharactersCannotCrossAConnectionOrModeBoundary() {
        for (event in listOf(TerminalEvent.CLOSED, TerminalEvent.BACKGROUND, TerminalEvent.LOST, TerminalEvent.OPENED)) {
            val b = TerminalBuffer()
            b.receive(bytes(0xE4), TerminalMode.TEXT)
            b.info(event)
            b.receive(bytes(0xB8, 0xAD), TerminalMode.TEXT)
            assertEquals(listOf("�", "", "��"), b.texts())
        }
        val b = TerminalBuffer()
        b.text("前一行\u001b]title")
        b.receive(bytes(7), TerminalMode.HEX)
        b.text("OK\r\n")
        assertEquals(listOf("前一行", "07", "OK"), b.texts())
        b.receive(bytes(0xE4), TerminalMode.TEXT)
        b.changeMode(TerminalMode.HEX)
        b.changeMode(TerminalMode.TEXT)
        b.receive(bytes(0xB8, 0xAD), TerminalMode.TEXT)
        assertEquals(listOf("�", "��"), b.texts().takeLast(2))
    }

    @Test
    fun chunksAcrossInternalBufferBoundariesPreserveEmojiColorsAndOldSnapshots() {
        val text = "x".repeat(1023) + "😀"
        val data = ("\u001B[31m" + "$text\n".repeat(9)).toByteArray()
        val b = TerminalBuffer()
        for (arr in data.toList().chunked(2047)) b.receive(arr.toByteArray(), TerminalMode.TEXT)
        val snap = b.snapshot()
        assertEquals(List(9) { text }, snap.map { it.text })
        assertTrue(snap.all { it.spans.single().end == text.length })
        b.text("灰色\u001B[0m!\r\n")
        b.clear()
        b.text("z")
        assertEquals(List(9) { text }, snap.map { it.text })
        assertTrue(b.snapshot().single().spans.isEmpty())
    }

    @Test
    fun incompleteUtf8IsReplacedBeforePlainTextAndWhenClosed() {
        for (partial in listOf(bytes(0xE0), bytes(0xF0, 0x9F), bytes(0xF0, 0x9F, 0xA7))) {
            val b = TerminalBuffer()
            b.receive(partial, TerminalMode.TEXT)
            b.receive(ByteArray(2_048) { 65 }, TerminalMode.TEXT)
            assertEquals("�" + "A".repeat(2_048), b.texts().joinToString(""))
            b.clear()
            b.text("完整")
            b.info(TerminalEvent.CLOSED)
            assertEquals("完整", b.texts().first())
            b.clear()
            b.text("半截")
            b.receive(partial, TerminalMode.TEXT)
            b.info(TerminalEvent.LOST)
            assertEquals("半截�", b.texts().first())
        }
    }

    @Test
    fun reusedUsbBufferOnlyContributesTheReportedPrefix() {
        val b = TerminalBuffer()
        val part = "Axyz".toByteArray()
        b.receive(part, TerminalMode.TEXT, 1)
        part[0] = 'B'.code.toByte()
        b.receive(part, TerminalMode.TEXT, 1)
        b.receive(part, TerminalMode.HEX, 2)
        part.fill(0)
        b.receive(part, TerminalMode.HEX, 1)
        assertEquals(listOf("AB", "42 78 00"), b.texts())
    }

    @Test
    fun hexValidationAndConversionAgree() {
        for (text in listOf("", "  ", "０１", "1", "0x", "0x2G", ";: 00, FF :01", "1 2", "0xff", "aAbB", "abcd0xab")) {
            assertEquals(text, TerminalInput.hex(text) != null, TerminalInput.validHex(text))
        }
    }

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
        assertEquals(listOf("A�B", "a       b·c·"), b.texts())
    }

    @Test
    fun colorCodesBecomeSpans() {
        val b = TerminalBuffer()
        b.text("\u001B[38;2;255;130;0mab\u001B[0mc\r\n\u001B[97md")
        val (first, second) = b.snapshot()
        assertEquals("abc", first.text)
        assertEquals(listOf(ColorSpan(0, 2, 0xFF8200)), first.spans)
        assertEquals("d", second.text)
        assertEquals(listOf(ColorSpan(0, 1, 0xFFFFFF)), second.spans)
    }

    @Test
    fun colorLastsAcrossLinesAndChunks() {
        val b = TerminalBuffer()
        b.text("\u001B[38;5;")
        b.text("196ma\nb")
        val red = 0xFF0000
        assertEquals(listOf("a", "b"), b.texts())
        assertTrue(b.snapshot().all { it.spans == listOf(ColorSpan(0, 1, red)) })
        b.info(TerminalEvent.OPENED)
        b.text("c")
        assertTrue(b.snapshot().last().spans.isEmpty())
    }

    @Test
    fun unknownCodesAreSwallowed() {
        val b = TerminalBuffer()
        b.text("\u001B[?25l\u001B[2;5Ha\u001B(Bb\u001B]0;title\u0007c\u001B]0;title\u001B\\d\u001B[4me")
        assertEquals(listOf("abcde"), b.texts())
    }

    @Test
    fun unfinishedStringCodeDoesNotSwallowTheNextLine() {
        val b = TerminalBuffer()
        b.text("\u001B]oops\nok")
        assertEquals("ok", b.texts().last())
    }

    @Test
    fun lineEditingFollowsTheCursor() {
        val b = TerminalBuffer()
        b.text("help\b \b\b \b")
        assertEquals("he", b.texts().single().trimEnd())
        b.text("y")
        assertEquals("hey", b.texts().single().trimEnd())
        b.text("\nabcd\u001B[2D\u001B[1PX")
        assertEquals("abX", b.texts().last())
        b.text("\nabcd\u001B[3D\u001B[K")
        assertEquals("a", b.texts().last())
        b.text("\nab\u001B[1D\u001B[1@-")
        assertEquals("a-b", b.texts().last())
        b.text("\n\u001B[3Cx")
        assertEquals("   x", b.texts().last())
    }

    @Test
    fun clearScreenCodeDropsEarlierLines() {
        val b = TerminalBuffer()
        b.text("a\nb\u001B[2J\u001B[Hc")
        assertEquals(listOf("c"), b.texts())
    }

    @Test
    fun hugeCursorMovesStayBounded() {
        val b = TerminalBuffer()
        repeat(50) { b.text("\u001B[99999Cx") }
        assertTrue(b.texts().single().length < 1000)
    }

    // ── 从不换行的长行 ──

    /** 前后的字都不一样，少一个、多一个、换了位置都比得出来。 */
    private fun endless(length: Int) = String(CharArray(length) { 'a' + it % 26 })

    @Test
    fun lineThatNeverEndsGoesOnInTheNextOne() {
        val all = endless(LIMIT * 2 + 100)
        for (size in listOf(1, 7, 1000, all.length)) {
            val b = TerminalBuffer()
            all.chunked(size).forEach { b.text(it) }
            assertEquals("每次收 $size 个字", all.chunked(LIMIT), b.texts())
        }
    }

    @Test
    fun lineOfExactlyTheLimitGetsNoEmptyLineAfterIt() {
        val full = endless(LIMIT)
        val b = TerminalBuffer()
        b.text("$full\r\nok\n$full\n\nend")
        assertEquals(listOf(full, "ok", full, "", "end"), b.texts())
    }

    @Test
    fun colorGoesOnAfterALongLineIsBroken() {
        val b = TerminalBuffer()
        b.text("ab\u001B[31m" + endless(LIMIT) + "\u001B[0mc")
        val (first, second) = b.snapshot()
        val red = AnsiColors.indexed(1)
        assertEquals(LIMIT, first.text.length)
        assertEquals(listOf(ColorSpan(2, LIMIT, red)), first.spans)
        assertEquals(3, second.text.length)
        assertEquals(listOf(ColorSpan(0, 2, red)), second.spans)
    }

    @Test
    fun cursorCodesOnlyReachTheCurrentPieceOfABrokenLine() {
        val full = endless(LIMIT)
        fun after(codes: String): List<String> {
            val b = TerminalBuffer()
            b.text(full + "abc" + codes)
            return b.texts()
        }
        // 回到行首、退过头，都停在断开以后这一段的开头，写上去盖掉的也是这一段
        assertEquals(listOf(full, "Xbc"), after("\u001B[GX"))
        assertEquals(listOf(full, "Xbc"), after("\b".repeat(9) + "X"))
        assertEquals(listOf(full, "Xbc"), after("\u001B[99DX"))
        assertEquals(listOf(full, "a"), after("\u001B[2D\u001B[K"))
        assertEquals(listOf(full, "X"), after("\u001B[2K\u001B[GX"))
        // 回车在这里也算换行：接着写到新的一行，前面两段都不动，不多出空行
        assertEquals(listOf(full, "abc", "X"), after("\rX"))
        assertEquals(listOf(full, "abc", "X"), after("\r\nX"))
    }

    @Test
    fun fullLineIsNotBrokenWhileTheCursorIsBackInside() {
        val full = endless(LIMIT)
        val b = TerminalBuffer()
        b.text("$full\u001B[GXY")
        assertEquals(listOf("XY" + full.drop(2)), b.texts())
    }

    @Test
    fun tabsStillLeaveAGapFarIntoALongLine() {
        val b = TerminalBuffer()
        b.text("a".repeat(600) + "\tb\tc")
        assertEquals("a".repeat(600) + " ".repeat(8) + "b" + " ".repeat(7) + "c", b.texts().single())
        b.clear()
        b.text("a".repeat(LIMIT - 3) + "\tb")
        assertEquals(listOf("a".repeat(LIMIT - 3) + "   ", "b"), b.texts())
        b.clear()
        b.text("a".repeat(LIMIT) + "\tb")
        assertEquals(listOf("a".repeat(LIMIT), "        b"), b.texts())
    }

    @Test
    fun emojiIsNotSplitBetweenTwoLines() {
        val almost = endless(LIMIT - 1)
        val b = TerminalBuffer()
        b.text("$almost\uD83D\uDE00b")
        assertEquals(listOf("$almost\uD83D\uDE00", "b"), b.texts())
    }

    @Test
    fun insertedBlanksDoNotGrowTheLineForever() {
        val b = TerminalBuffer()
        b.text("ab\u001B[D")
        repeat(100) { b.text("\u001B[512@") }
        assertEquals("a".padEnd(LIMIT), b.texts().single())
    }

    @Test
    fun piecesOfALongLineCountTowardsTheLineLimit() {
        val all = endless(LIMIT * 5)
        val b = TerminalBuffer(maxLines = 3)
        b.text("first\n$all")
        assertEquals(all.takeLast(LIMIT * 3).chunked(LIMIT), b.texts())
        val ids = b.snapshot().map { it.id }
        assertEquals(ids.sorted().distinct(), ids)
    }

    @Test
    fun aMegabyteWithoutLineBreaksStaysBounded() {
        val chunk = endless(4096)
        val b = TerminalBuffer(maxLines = 500)
        repeat(256) {
            b.text(chunk)
            // 界面隔一会儿来取一次，每次取到的都不超过上限
            assertTrue(b.snapshot().sumOf { it.text.length } <= 500 * LIMIT)
        }
        assertEquals(500, b.snapshot().size)
        assertEquals(chunk.repeat(256).takeLast(500 * LIMIT), b.texts().joinToString(""))
    }

    @Test
    fun hexRowsAreNotAffectedByTheTextLimit() {
        val b = TerminalBuffer(maxLines = 1000)
        b.text(endless(LIMIT + 1))
        b.receive(ByteArray(4000) { it.toByte() }, TerminalMode.HEX)
        b.text("x")
        val lines = b.texts()
        assertEquals(2 + 4000 / TerminalBuffer.HEX_PER_LINE + 1, lines.size)
        assertTrue(lines.subList(2, lines.size - 1).all { it.length == 23 })
        assertEquals("x", lines.last())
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
    fun hexRowsReadTheSameHoweverTheBytesArrive() {
        val all = ByteArray(256) { it.toByte() }
        val expected = all.toList().chunked(TerminalBuffer.HEX_PER_LINE) { row ->
            row.joinToString(" ") { String.format(Locale.ROOT, "%02X", it.toInt() and 0xFF) }
        }
        for (size in listOf(1, 3, 8, 13, 256)) {
            val b = TerminalBuffer()
            for (from in all.indices step size) {
                b.receive(all.copyOfRange(from, minOf(all.size, from + size)), TerminalMode.HEX)
            }
            assertEquals("每次收 $size 个字节", expected, b.texts())
        }
    }

    @Test
    fun unfinishedLineIsKeptWithoutAnyoneLookingAtIt() {
        val b = TerminalBuffer()
        b.text("ab")
        b.text("\u001B[31mc")
        b.info(TerminalEvent.CLOSED)
        b.text("d")
        b.receive(bytes(0x0F), TerminalMode.HEX)
        val lines = b.snapshot()
        assertEquals(listOf("abc", "", "d", "0F"), lines.map { it.text })
        assertEquals(1, lines[0].spans.size)
        assertEquals(2, lines[0].spans.single().start)
    }

    @Test
    fun lookingInTheMiddleOfALineDoesNotDisturbIt() {
        val b = TerminalBuffer()
        b.text("ab")
        assertEquals(listOf("ab"), b.texts())
        assertEquals(listOf("ab"), b.texts())
        b.text("c\b\bX")
        assertEquals(listOf("aXc"), b.texts())
        b.text("\n")
        assertEquals(listOf("aXc"), b.texts())
    }

    @Test
    fun lineRemembersHowManyColumnsItTakes() {
        val line = TerminalLine(0, LineKind.RX, "温度 23  ")
        assertEquals(TerminalFit.width(line.text), line.columns)
        assertEquals(1, line.copy(text = "a").columns)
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

    private companion object {
        const val LIMIT = TerminalBuffer.LINE_LIMIT
    }

    @Test
    fun completedColorSurvivesHexButDoesNotCrossSessions() {
        val b = TerminalBuffer()
        b.text("\u001B[31mA\u001B[3")
        b.receive(bytes(1), TerminalMode.HEX)
        b.text("B")
        val after = b.snapshot()
        assertEquals("B", after.last().text)
        assertEquals(after.first().spans.single(), after.last().spans.single())
        b.info(TerminalEvent.OPENED)
        b.text("C")
        assertTrue(b.snapshot().last().spans.isEmpty())
    }

    @Test
    fun dropsHalfReceivedTextWhenSwitchingToHexOrReopening() {
        // 半个汉字、半截颜色码
        for (half in listOf(bytes(0xE4, 0xBD), bytes(0x1B, 0x5B, 0x33))) {
            val hex = TerminalBuffer(64)
            hex.receive(half, TerminalMode.TEXT)
            hex.receive(bytes(0x01), TerminalMode.HEX)
            hex.receive("OK".toByteArray(), TerminalMode.TEXT)
            assertEquals("OK", hex.snapshot().last().text)
            val reopened = TerminalBuffer(64)
            reopened.receive(half, TerminalMode.TEXT)
            reopened.info(TerminalEvent.OPENED)
            reopened.receive("OK".toByteArray(), TerminalMode.TEXT)
            assertEquals("OK", reopened.snapshot().last().text)
        }
    }
}
