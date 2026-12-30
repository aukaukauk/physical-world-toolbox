package dev.toolbox.feature.irremote

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalViewTest {

    private fun view(code: IrCode) = codeView(code, IrEncoder.encode(code))

    @Test
    fun `NEC splits into leader, address, inverse, command, inverse`() {
        val v = view(IrCode(IrProtocol.NEC, 0x04, 0x08))
        assertEquals(
            listOf(SegmentKind.LEADER, SegmentKind.ADDRESS, SegmentKind.ADDRESS_INVERSE, SegmentKind.COMMAND, SegmentKind.COMMAND_INVERSE),
            v.segments.map { it.kind },
        )
        assertEquals("04 FB 08 F7", v.valuesText)
        // 前导 8960 + 4480；16 个 1（2240）、16 个 0（1120）；收尾 560 亮
        assertEquals(WaveSegment(SegmentKind.LEADER, 0, 13_440), v.segments[0])
        assertEquals(13_440L + 53_760, v.segments.last().endMicros)
        assertEquals(67_760L, v.frameMicros)
        assertEquals(34, v.marks)
        assertEquals(1, v.frames)
        assertEquals("67.8", formatFrameMillis(v.frameMicros))
    }

    @Test
    fun `segments follow each other without gaps`() {
        for (p in IrProtocol.entries) {
            val v = view(IrCode(p, 1, 0x15))
            v.segments.zipWithNext().forEach { (a, b) -> assertEquals(p.name, a.endMicros, b.startMicros) }
            assertTrue(p.name, v.segments.all { it.endMicros <= v.frameMicros && it.startMicros < it.endMicros })
        }
    }

    @Test
    fun `extended NEC sends the low address byte first`() {
        assertEquals("34 12 08 F7", view(IrCode(IrProtocol.NEC_EXTENDED, 0x1234, 0x08)).valuesText)
        assertEquals("07 07 E6 19", view(IrCode(IrProtocol.SAMSUNG32, 0x07, 0xE6)).valuesText)
    }

    @Test
    fun `sony shows the first of its three frames, command before address`() {
        val v = view(IrCode(IrProtocol.SONY12, 0x01, 0x15))
        assertEquals(3, v.frames)
        assertEquals(13, v.marks)
        assertEquals(listOf(SegmentKind.LEADER, SegmentKind.COMMAND, SegmentKind.ADDRESS), v.segments.map { it.kind })
        assertEquals("15 01", v.valuesText)
        assertEquals(v.frameMicros, v.segments.last().endMicros)
        val twenty = view(IrCode(IrProtocol.SONY20, (0x5A shl 5) or 0x03, 0x15))
        assertEquals("15 03 5A", twenty.valuesText)
    }

    @Test
    fun `RC5 and RC6 are cut by fixed bit times`() {
        val rc5 = view(IrCode(IrProtocol.RC5, 0x01, 0x0C))
        assertEquals(listOf(SegmentKind.START, SegmentKind.TOGGLE, SegmentKind.ADDRESS, SegmentKind.COMMAND), rc5.segments.map { it.kind })
        assertEquals("01 0C", rc5.valuesText)
        assertEquals("第 7 位编在起始那一段里，值要写全", "01 45", view(IrCode(IrProtocol.RC5, 0x01, 0x45)).valuesText)
        assertEquals(1, rc5.frames)
        val rc6 = view(IrCode(IrProtocol.RC6_MODE0, 0x00, 0x0C))
        assertEquals(WaveSegment(SegmentKind.LEADER, 0, 3_552), rc6.segments.first())
        assertEquals("00 0C", rc6.valuesText)
    }

    @Test
    fun `a raw pattern has no segments and stops at its last mark`() {
        val even = signalView(IrPattern(38_000, intArrayOf(9_000, 4_500, 560, 560, 560, 30_000)))
        assertNull(even.valuesText)
        assertEquals(5, even.frameEnd)
        assertEquals(3, even.marks)
        assertEquals(15_180L, even.frameMicros)
        val odd = signalView(IrPattern(38_000, intArrayOf(500, 500, 500)))
        assertEquals(3, odd.frameEnd)
        assertEquals(1, odd.frames)
        val twoFrames = signalView(IrPattern(38_000, intArrayOf(500, 20_000, 500, 20_000)))
        assertEquals(2, twoFrames.frames)
        assertEquals(500L, twoFrames.frameMicros)
    }

    @Test
    fun `library pulse distance codes are split by bytes from the low end`() {
        val pattern = IrPattern(38_000, IntArray(2 + 2 * 12 + 2) { if (it % 2 == 0) 500 else 1_000 })
        val segments = byteSegments(pattern, 0xABC, 12)
        assertEquals(listOf(SegmentKind.LEADER, SegmentKind.DATA, SegmentKind.DATA), segments.map { it.kind })
        assertEquals(listOf(null, 0xBC, 0x0A), segments.map { it.value })
        assertEquals("1F3", hex(0x1F3))
    }
}
