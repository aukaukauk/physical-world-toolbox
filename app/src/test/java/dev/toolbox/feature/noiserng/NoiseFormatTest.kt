package dev.toolbox.feature.noiserng

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseFormatTest {

    @Test
    fun `three kinds of minus and full width digits`() {
        assertEquals(ParsedInt.Value(-5), NoiseFormat.parseInt("−5"))
        assertEquals(ParsedInt.Value(-5), NoiseFormat.parseInt("-5"))
        assertEquals(ParsedInt.Value(-5), NoiseFormat.parseInt("－５"))
        assertEquals(ParsedInt.Value(42), NoiseFormat.parseInt(" 0042 "))
        assertEquals(ParsedInt.Value(0), NoiseFormat.parseInt("-0"))
    }

    @Test
    fun `range limits and garbage`() {
        assertEquals(ParsedInt.Value(1_000_000_000), NoiseFormat.parseInt("1000000000"))
        assertEquals(ParsedInt.Value(-1_000_000_000), NoiseFormat.parseInt("-1000000000"))
        assertEquals(ParsedInt.OutOfRange, NoiseFormat.parseInt("1000000001"))
        assertEquals(ParsedInt.OutOfRange, NoiseFormat.parseInt("-99999999999999999999"))
        assertEquals(ParsedInt.NotInteger, NoiseFormat.parseInt(""))
        assertEquals(ParsedInt.NotInteger, NoiseFormat.parseInt("-"))
        assertEquals(ParsedInt.NotInteger, NoiseFormat.parseInt("1.5"))
        assertEquals(ParsedInt.NotInteger, NoiseFormat.parseInt("--1"))
    }

    @Test
    fun `range check gives a reason`() {
        assertEquals(RangeInput.Valid(1, 100), NoiseFormat.checkRange("1", "100"))
        assertEquals(100L, (NoiseFormat.checkRange("1", "100") as RangeInput.Valid).size)
        assertEquals(2_000_000_001L, (NoiseFormat.checkRange("−1000000000", "1000000000") as RangeInput.Valid).size)
        assertEquals(RangeInput.Invalid(RangeError.MIN_GREATER), NoiseFormat.checkRange("10", "5"))
        assertEquals(RangeInput.Invalid(RangeError.NOT_INTEGER), NoiseFormat.checkRange("", "5"))
        assertEquals(RangeInput.Invalid(RangeError.OUT_OF_RANGE), NoiseFormat.checkRange("1", "1000000001"))
    }

    @Test
    fun `input filter keeps digits and one leading minus`() {
        assertEquals("-1234", NoiseFormat.sanitizeIntInput("－１２a3−4"))
        assertEquals("-5", NoiseFormat.sanitizeIntInput("−5"))
        assertEquals("12", NoiseFormat.sanitizeIntInput("1-2"))
        assertEquals("12345678901", NoiseFormat.sanitizeIntInput("123456789012345"))
        assertEquals("-1234567890", NoiseFormat.sanitizeIntInput("-12345678901"))
    }

    @Test
    fun `list drops blanks and stops at 200`() {
        val text = (1..205).joinToString("\n") { "  name $it  " } + "\n\n   \n"
        val list = NoiseFormat.parseList(text)
        assertEquals(200, list.items.size)
        assertEquals("name 1", list.items.first())
        assertEquals("name 200", list.items.last())
        assertTrue(list.truncated)
        val short = NoiseFormat.parseList(" 甲 \r\n\n乙\n")
        assertEquals(listOf("甲", "乙"), short.items)
        assertFalse(short.truncated)
        assertEquals(emptyList<String>(), NoiseFormat.parseList("\n \n").items)
    }

    private val bytes = listOf(0x3f, 0x9a, 0x2c, 0x10, 0x0b, 0x77).map { it.toLong() }

    @Test
    fun `hex is grouped for display and plain for copying`() {
        assertEquals("3f9a2c10 0b77", NoiseFormat.hexGroups(bytes))
        assertEquals("3f9a2c100b77", NoiseFormat.hex(bytes))
        assertEquals("3f9a2c10…", NoiseFormat.hexShort(bytes))
        assertEquals("3f9a", NoiseFormat.hexShort(bytes.take(2)))
        val full = NoiseFormat.hexGroups(List(32) { 0xABL })
        assertEquals(71, full.length)
        assertEquals(8, full.split(' ').size)
    }

    @Test
    fun `dice and integers`() {
        val dice = listOf(3L, 5L, 6L)
        assertEquals("3 + 5 + 6", NoiseFormat.diceTerms(dice))
        assertEquals("14（3 5 6）", NoiseFormat.diceHistory(dice))
        assertEquals("4", NoiseFormat.diceHistory(listOf(4L)))
        assertEquals("14（3 + 5 + 6）", NoiseFormat.diceResult(dice))
        assertEquals("4", NoiseFormat.diceResult(listOf(4L)))
        assertEquals("−5", NoiseFormat.signed(-5))
        assertEquals("7", NoiseFormat.signed(7))
        assertEquals("abcdefghijk…", NoiseFormat.pickShort("abcdefghijklmnop"))
        assertEquals("张三", NoiseFormat.pickShort("张三"))
    }

    @Test
    fun `numbers for the cards`() {
        assertEquals("50.3 %", NoiseFormat.percent(2062, 4096))
        assertEquals("+2.1", NoiseFormat.z(2.0658))
        assertEquals("−0.9", NoiseFormat.z(-0.8797))
        assertEquals("+0.0", NoiseFormat.z(-0.01))
        assertEquals("10.2", NoiseFormat.chi2(10.15625))
        assertEquals("0.85", NoiseFormat.bitsPerSymbol(852))
        assertEquals("1.00", NoiseFormat.bitsPerSymbol(1000))
        assertEquals("4.0", NoiseFormat.averageBits(4.0))
        assertEquals("5.33", NoiseFormat.averageBits(16.0 / 3))
        assertEquals("8.96", NoiseFormat.averageBits(8.96))
        assertEquals("6.4", NoiseFormat.averageBits(6.4))
        assertEquals("33.29", NoiseFormat.averageBits(33.286))
        assertEquals("512", NoiseFormat.rate(512.0))
        assertEquals("2.4", NoiseFormat.noise(2.43))
    }
}
