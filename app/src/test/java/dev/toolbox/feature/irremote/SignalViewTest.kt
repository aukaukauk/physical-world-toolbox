package dev.toolbox.feature.irremote

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignalViewTest {

    private fun view(code: IrCode) = codeView(code, IrEncoder.encode(code))

    @Test
    fun `NEC reads address, inverse, command, inverse`() {
        val v = view(IrCode(IrProtocol.NEC, 0x04, 0x08))
        assertEquals("04 FB 08 F7", v.valuesText)
        // 前导 8960 + 4480；16 个 1（2240）、16 个 0（1120）；收尾 560 亮
        assertEquals(67_760L, v.frameMicros)
        assertEquals(2 + 2 * 32 + 1, v.frameEnd)
    }

    @Test
    fun `extended NEC sends the low address byte first`() {
        assertEquals("34 12 08 F7", view(IrCode(IrProtocol.NEC_EXTENDED, 0x1234, 0x08)).valuesText)
        assertEquals("07 07 E6 19", view(IrCode(IrProtocol.SAMSUNG32, 0x07, 0xE6)).valuesText)
    }

    @Test
    fun `sony shows the first of its three frames, command before address`() {
        val v = view(IrCode(IrProtocol.SONY12, 0x01, 0x15))
        assertEquals("前导和 12 位共 13 段亮，停在最后一段亮", 25, v.frameEnd)
        assertEquals("15 01", v.valuesText)
        val twenty = view(IrCode(IrProtocol.SONY20, (0x5A shl 5) or 0x03, 0x15))
        assertEquals("15 03 5A", twenty.valuesText)
    }

    @Test
    fun `RC5 and RC6 show address then command`() {
        assertEquals("01 0C", view(IrCode(IrProtocol.RC5, 0x01, 0x0C)).valuesText)
        assertEquals("第 7 位编在起始那一段里，值要写全", "01 45", view(IrCode(IrProtocol.RC5, 0x01, 0x45)).valuesText)
        assertEquals("00 0C", view(IrCode(IrProtocol.RC6_MODE0, 0x00, 0x0C)).valuesText)
    }

    @Test
    fun `a raw pattern has no values and stops at its last mark`() {
        val even = signalView(IrPattern(38_000, intArrayOf(9_000, 4_500, 560, 560, 560, 30_000)))
        assertNull(even.valuesText)
        assertEquals(5, even.frameEnd)
        assertEquals(15_180L, even.frameMicros)
        val odd = signalView(IrPattern(38_000, intArrayOf(500, 500, 500)))
        assertEquals(3, odd.frameEnd)
        val twoFrames = signalView(IrPattern(38_000, intArrayOf(500, 20_000, 500, 20_000)))
        assertEquals(500L, twoFrames.frameMicros)
    }

    @Test
    fun `library pulse distance codes are split by bytes from the low end`() {
        assertEquals(listOf(0xBC, 0x0A), byteValues(0xABC, 12))
    }
}
