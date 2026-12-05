package dev.toolbox.feature.irlibrary

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class LibraryEncoderTest {

    /** 时序表，和被测代码分开写一份。 */
    private data class Timing(val carrier: Int, val hm: Int, val hs: Int, val bm: Int, val one: Int, val zero: Int, val period: Int)

    private val nec = Timing(38_000, 8_960, 4_480, 560, 1_680, 560, 110_000)
    private val samsung = Timing(38_000, 4_480, 4_480, 560, 1_680, 560, 110_000)
    private val kaseikyo = Timing(38_000, 3_456, 1_728, 432, 1_296, 432, 130_000)
    private val rca = Timing(56_000, 4_000, 4_000, 500, 2_000, 1_000, 64_500)
    private val pioneer = Timing(40_000, 8_500, 4_225, 500, 1_500, 500, 87_225)

    /** 按发送顺序的位串拼出一帧：头 + 每位 + 收尾的亮 + 尾段。 */
    private fun frame(t: Timing, bits: String): IntArray {
        val out = mutableListOf(t.hm, t.hs)
        for (c in bits) {
            out += t.bm
            out += if (c == '1') t.one else t.zero
        }
        out += t.bm
        out += t.period - out.sum()
        return out.toIntArray()
    }

    private fun flipper(protocol: String, address: Long, command: Long): IrPattern {
        val lookup = flipperWire(protocol, address, command)
        assertTrue("$protocol 应当能发：$lookup", lookup is WireLookup.Ok)
        return pattern((lookup as WireLookup.Ok).wire)!!
    }

    private fun irdb(protocol: String, d: Int, s: Int, f: Int): WireLookup = irdbWire(protocol, d, s, f)

    private fun irdbPattern(protocol: String, d: Int, s: Int, f: Int): IrPattern {
        val lookup = irdb(protocol, d, s, f)
        assertTrue("$protocol 应当能发：$lookup", lookup is WireLookup.Ok)
        return pattern((lookup as WireLookup.Ok).wire)!!
    }

    @Test
    fun `protocols the existing encoder knows go through it`() {
        assertEquals(IrEncoder.encode(IrCode(IrProtocol.NEC, 4, 8)), flipper("NEC", 0x04, 0x08))
        assertEquals(IrEncoder.encode(IrCode(IrProtocol.SONY20, 0x1E3A, 0x2D)), flipper("SIRC20", 0x1E3A, 0x2D))
        assertEquals(IrEncoder.encode(IrCode(IrProtocol.SAMSUNG32, 0x07, 0xE6)), flipper("Samsung32", 0x07, 0xE6))
    }

    @Test
    fun `RC5X sets the seventh command bit`() {
        val p = flipper("RC5X", 0x13, 0x10)
        assertEquals(IrEncoder.encode(IrCode(IrProtocol.RC5, 0x13, 0x50)), p)
        val units = p.timingsMicros.take(19).map { (it / 889.0).roundToInt() }
        assertEquals(listOf(2, 1, 1, 2, 2, 1, 1, 2, 1, 1, 2, 2, 2, 1, 1, 1, 1, 1, 1), units)
    }

    @Test
    fun `NECext with an inverted command matches the existing extended NEC`() {
        val p = flipper("NECext", 0xC7EA, 0xE817)
        assertEquals(IrEncoder.encode(IrCode(IrProtocol.NEC_EXTENDED, 0xC7EA, 0x17)), p)
        assertEquals(40_000, p.timingsMicros.last())
    }

    @Test
    fun `NECext sends the full 16-bit command`() {
        val p = flipper("NECext", 0x87EE, 0xA05D)
        val expected = frame(nec, "01110111111000011011101000000101")
        assertArrayEquals(expected, p.timingsMicros)
        assertEquals(68, p.timingsMicros.size)
        assertEquals(41_120, p.timingsMicros.last())
        assertEquals(110_000L, p.totalMicros)
        assertEquals(38_000, p.carrierHz)
    }

    @Test
    fun `NEC42 and NEC42ext lay out 42 bits`() {
        val p = flipper("NEC42", 0x0123, 0x45)
        assertArrayEquals(frame(nec, "110001001000000111011011111010001001011101"), p.timingsMicros)
        assertEquals(88, p.timingsMicros.size)
        assertEquals(25_440, p.timingsMicros.last())

        val ext = flipper("NEC42ext", 0x2ABCDEF, 0x1234)
        assertArrayEquals(frame(nec, "111101111011001111010101010010110001001000"), ext.timingsMicros)
        assertEquals(23_200, ext.timingsMicros.last())

        val allOnes = flipper("NEC42ext", 0x3FFFFFF, 0xFFFF)
        assertEquals(1_920, allOnes.timingsMicros.last())
    }

    @Test
    fun `Kaseikyo packs vendor, checks and command into six bytes`() {
        // 字节 54 32 40 B1 01 F0，各字节从低位发
        val p = flipper("Kaseikyo", 0x325441, 0x1B)
        assertArrayEquals(frame(kaseikyo, "001010100100110000000010100011011000000000001111"), p.timingsMicros)
        assertEquals(100, p.timingsMicros.size)
        assertEquals(69_088, p.timingsMicros.last())
        assertEquals(38_000, p.carrierHz)
    }

    @Test
    fun `RCA and Pioneer carry inverted copies`() {
        val rcaPattern = flipper("RCA", 0xF, 0x54)
        assertArrayEquals(frame(rca, "111100101010000011010101"), rcaPattern.timingsMicros)
        assertEquals(52, rcaPattern.timingsMicros.size)
        assertEquals(64_500L, rcaPattern.totalMicros)
        assertEquals(8_000, rcaPattern.timingsMicros.last())
        assertEquals(56_000, rcaPattern.carrierHz)

        val pio = flipper("Pioneer", 0xAF, 0x36)
        val single = frame(pioneer, "11110101000010100110110010010011")
        assertEquals(68, single.size)
        assertEquals(26_000, single.last())
        assertArrayEquals(single + single, pio.timingsMicros)
        assertEquals(136, pio.timingsMicros.size)
        assertEquals(174_450L, pio.totalMicros)
        assertEquals(40_000, pio.carrierHz)
    }

    @Test
    fun `protocol names ignore case and unknown ones are reported`() {
        assertEquals(flipper("NEC", 4, 8), flipper("nec", 4, 8))
        assertEquals(WireLookup.UnknownProtocol("JVC"), flipperWire("JVC", 3, 0x17))
    }

    @Test
    fun `Flipper addresses are masked to the protocol width`() {
        assertEquals(flipper("NEC", 0x04, 0x08), flipper("NEC", 0x1204, 0x3308))
    }

    @Test
    fun `IRDB NEC rows become plain or extended NEC`() {
        assertEquals(WireLookup.Ok(WireCode.Builtin(IrCode(IrProtocol.NEC, 4, 8))), irdb("NEC1", 4, -1, 8))
        assertEquals(WireLookup.Ok(WireCode.Builtin(IrCode(IrProtocol.NEC, 4, 8))), irdb("NEC1", 4, 251, 8))
        assertEquals(WireLookup.Ok(WireCode.Builtin(IrCode(IrProtocol.NEC_EXTENDED, 0xC7EA, 0x17))), irdb("NEC1", 234, 199, 23))
        assertEquals(WireLookup.OutOfRange("NEC1"), irdb("NEC1", 4, -1, 256))
    }

    @Test
    fun `IRDB NECx rows become Samsung32 or a Samsung-timed frame`() {
        assertEquals(WireLookup.Ok(WireCode.Builtin(IrCode(IrProtocol.SAMSUNG32, 7, 2))), irdb("NECx2", 7, 7, 2))
        val p = irdbPattern("NECx2", 7, 8, 2)
        assertArrayEquals(frame(samsung, "11100000000100000100000010111111"), p.timingsMicros)
        assertEquals(51_200, p.timingsMicros.last())
    }

    @Test
    fun `IRDB Sony, RC5, RC6 and Panasonic rows`() {
        assertEquals(WireLookup.Ok(WireCode.Builtin(IrCode(IrProtocol.SONY20, 0x1E3A, 0x2D))), irdb("Sony20", 26, 241, 45))
        assertEquals(WireLookup.Ok(WireCode.Builtin(IrCode(IrProtocol.SONY12, 1, 0))), irdb("Sony12", 1, -1, 0))
        assertEquals(WireLookup.Ok(WireCode.Builtin(IrCode(IrProtocol.RC6_MODE0, 4, 12))), irdb("RC6", 4, -1, 12))
        assertEquals(IrEncoder.encode(IrCode(IrProtocol.RC5, 5, 70)), irdbPattern("RC5", 5, -1, 70))

        // 字节 02 20 80 00 3D BD
        val pana = irdbPattern("Panasonic", 128, 0, 61)
        val bytes = listOf(0x02, 0x20, 0x80, 0x00, 0x3D, 0xBD)
        val bits = bytes.joinToString("") { b -> (0 until 8).joinToString("") { i -> if ((b shr i) and 1 == 1) "1" else "0" } }
        assertArrayEquals(frame(kaseikyo, bits), pana.timingsMicros)
        assertEquals(70_816, pana.timingsMicros.last())
    }

    @Test
    fun `IRDB unknown protocols and out-of-range values`() {
        assertEquals(WireLookup.UnknownProtocol("JVC"), irdb("JVC", 3, -1, 23))
        assertEquals(WireLookup.OutOfRange("Sony12"), irdb("Sony12", 32, -1, 0))
        assertEquals(WireLookup.OutOfRange("RC5"), irdb("RC5", 1, -1, 128))
        assertEquals(WireLookup.OutOfRange("NEC1"), irdb("NEC1", -1, -1, 1))
    }

    @Test
    fun `toggle bit flips RC5 frames`() {
        val wire = (flipperWire("RC5", 1, 12) as WireLookup.Ok).wire
        assertTrue(wire.usesToggle())
        assertEquals(IrEncoder.encode(IrCode(IrProtocol.RC5, 1, 12), toggle = true), pattern(wire, toggle = true))
        assertTrue(!(flipperWire("NEC", 1, 12) as WireLookup.Ok).wire.usesToggle())
    }
}
