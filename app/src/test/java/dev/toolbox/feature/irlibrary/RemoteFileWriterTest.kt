package dev.toolbox.feature.irlibrary

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import dev.toolbox.feature.irremote.encodeOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteFileWriterTest {

    private fun reparse(signals: List<LibrarySignal>): List<LibrarySignal> {
        val result = parseRemoteFile(encodeRemoteFile(signals))
        assertTrue(result.toString(), result is ParseResult.Ok)
        return (result as ParseResult.Ok).remote.signals
    }

    @Test
    fun `parsed, raw and irdb keys read back unchanged`() {
        val signals = listOf(
            LibrarySignal("Power", SignalBody.Parsed("NEC", 0x04, 0x08)),
            LibrarySignal("Vol up", SignalBody.Parsed("NECext", 0xC7EA, 0xE817)),
            LibrarySignal("Kaseikyo", SignalBody.Parsed("Kaseikyo", 0x0002_2002L, 0x3D)),
            LibrarySignal("Mute", SignalBody.Raw(38_000, listOf(9_000, 4_500, 560, 560, 560))),
            LibrarySignal("Input, HDMI", SignalBody.Irdb("NEC1", 4, -1, 11)),
            LibrarySignal("名字: 带冒号", SignalBody.Irdb("Sony20", 26, 8, 21)),
        )
        assertEquals(signals, reparse(signals))
    }

    @Test
    fun `duplicate names stay separate keys in order`() {
        val signals = listOf(
            LibrarySignal("Power", SignalBody.Parsed("NEC", 0x04, 0x08)),
            LibrarySignal("Power", SignalBody.Parsed("Samsung32", 0x07, 0x02)),
        )
        assertEquals(signals, reparse(signals))
    }

    @Test
    fun `addresses are written as four little-endian bytes`() {
        assertEquals("EE 87 00 00", formatLeBytes(0x87EE))
        assertEquals("FF FF FF FF", formatLeBytes(0xFFFF_FFFFL))
        assertEquals(0x87EEL, parseLeBytes(formatLeBytes(0x87EE)))
    }

    @Test
    fun `the file starts with the flipper header`() {
        val text = encodeRemoteFile(listOf(LibrarySignal("A", SignalBody.Parsed("NEC", 1, 2))))
        assertTrue(text.startsWith("Filetype: IR signals file\nVersion: 1\n"))
    }

    /** 「手动」的码存进文件、再按文件里的写法编出来，和「手动」直接编的一样。 */
    @Test
    fun `manual codes saved to a file send the same waveform`() {
        val codes = listOf(
            IrCode(IrProtocol.NEC, 0x04, 0x08),
            IrCode(IrProtocol.NEC_EXTENDED, 0xC7EA, 0x17),
            IrCode(IrProtocol.SAMSUNG32, 0x07, 0x02),
            IrCode(IrProtocol.SONY12, 0x01, 0x15),
            IrCode(IrProtocol.SONY15, 0x97, 0x7F),
            IrCode(IrProtocol.SONY20, 0x1A3A, 0x15),
            IrCode(IrProtocol.RC5, 0x00, 0x0C),
            IrCode(IrProtocol.RC5, 0x1F, 0x7F),
            IrCode(IrProtocol.RC6_MODE0, 0x00, 0x0C),
        )
        for (code in codes) {
            val signal = reparse(listOf(LibrarySignal("k", code.toSignalBody()))).single()
            val info = prepareSignal(signal, hasEmitter = true, ranges = listOf(30_000..57_000))
            val expected = encodeOrNull(code)!!
            val actual = info.basePattern()!!
            assertEquals(code.toString(), expected.carrierHz, actual.carrierHz)
            assertArrayEquals(code.toString(), expected.timingsMicros, actual.timingsMicros)
        }
    }

    @Test
    fun `a pronto waveform becomes a raw key`() {
        val pattern = IrPattern(38_000, intArrayOf(9_000, 4_500, 560, 560))
        assertEquals(SignalBody.Raw(38_000, listOf(9_000, 4_500, 560, 560)), pattern.toSignalBody())
        assertNull(IrPattern(38_000, IntArray(MAX_RAW_TIMINGS + 1) { 560 }).toSignalBody())
        assertNull(IrPattern(38_000, intArrayOf(9_000, 0)).toSignalBody())
    }

    @Test
    fun `names are trimmed to one line and blank ones are refused`() {
        assertEquals("Vol up", cleanSignalName("  Vol\nup "))
        assertNull(cleanSignalName("  \n "))
        assertEquals(MAX_SIGNAL_NAME, cleanSignalName("x".repeat(80))!!.length)
        assertEquals("客厅 投影", cleanTitle(" 客厅\n投影 "))
        assertNull(cleanTitle(""))
    }
}
