package dev.toolbox.core.ir

import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProntoTest {
    @Test
    fun introAndRepeatAreReadOnceAndExportedAsASingleSequence() {
        // ProntoEdit 学习码定义：006D 表示周期约 26.296 µs。首次、重复各一对。
        val parsed = parsePronto(" 0000 006d\n0001\t0001 0001 0002 0010 0020 ")
        assertEquals(38_029, parsed.carrierHz)
        assertArrayEquals(intArrayOf(26, 53, 421, 841), parsed.timingsMicros)
        assertEquals("0000 006D 0002 0000 0001 0002 0010 0020", parsed.toPronto())
        assertEquals(parsed, parsePronto(parsed.toPronto()))
        assertEquals(IrPattern(38_029, intArrayOf(26, 53)), parsePronto("0000 006D 0000 0001 0001 0002"))
    }

    @Test
    fun exportsOddFinalMarkAndQuantizesToNearestCycle() {
        val raw = IrPattern(38_000, intArrayOf(560, 1690, 560))
        val wire = parsePronto(raw.toPronto())
        assertEquals(4, wire.timingsMicros.size)
        assertEquals(26, wire.timingsMicros.last())
        raw.timingsMicros.forEachIndexed { i, value -> assertTrue(abs(value - wire.timingsMicros[i]) <= 14) }
        assertEquals("0000 006D 0001 0000 0001 0001", IrPattern(38_000, intArrayOf(1, 1)).toPronto())
    }

    @Test
    fun rejectsMalformedDataAndUnrepresentableExport() {
        val badInputs = listOf(
            "", "0000 006D", "0100 006D 0001 0000 0001 0002", "0000 0000 0001 0000 0001 0002",
            "0000 006D 0000 0000", "0000 006D 0001 0001 0001 0002", "0000 006D 0001 0000 0001 0002 0003",
            "0000 006D 0001 0000 0000 0002", "0000 006D 0001 0000 FFFF GGGG",
            "0000 006D 0001 0000 10000 0001", "0000 0001 0001 0000 0001 0003",
        )
        for (input in badInputs) {
            assertThrows(input, IllegalArgumentException::class.java) { parsePronto(input) }
        }
        val badPatterns = listOf(
            IrPattern(38_000, intArrayOf()), IrPattern(1, intArrayOf(10, 20)),
            IrPattern(0, intArrayOf(10)), IrPattern(38_000, intArrayOf(0, 1)),
            IrPattern(38_000, intArrayOf(2_000_000)), IrPattern(38_000, IntArray(131_071) { 26 }),
        )
        for (pattern in badPatterns) assertThrows(IllegalArgumentException::class.java) { pattern.toPronto() }
    }
}
