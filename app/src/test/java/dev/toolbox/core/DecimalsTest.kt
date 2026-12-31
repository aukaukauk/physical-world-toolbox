package dev.toolbox.core

import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class DecimalsTest {

    private fun check(value: Double, decimals: Int) =
        assertEquals("$value, $decimals", String.format(Locale.ROOT, "%.${decimals}f", value), fixed(value, decimals))

    @Test
    fun `writes the same text as String format`() {
        val random = Random(7)
        for (decimals in 0..6) {
            for (scale in listOf(0.001, 1.0, 100.0, 1e5, 1e8)) {
                repeat(4_000) { check((random.nextDouble() - 0.5) * 2 * scale, decimals) }
            }
        }
    }

    @Test
    fun `values on a rounding boundary follow String format`() {
        for (decimals in 0..4) {
            for (k in -400..400) {
                val step = Math.pow(10.0, -decimals.toDouble())
                val half = (k + 0.5) * step
                check(half, decimals)
                check(Math.nextUp(half), decimals)
                check(Math.nextDown(half), decimals)
                check(k * step, decimals)
            }
        }
        // 界面里大多是 Float：展开成 Double 以后离边界很近
        for (k in -2_000..2_000) check((k * 0.05f).toDouble(), 1)
    }

    @Test
    fun `signs, zeros and odd values`() {
        assertEquals("-0.0", fixed(-0.04, 1))
        assertEquals("-0", fixed(-0.0, 0))
        assertEquals("0.00", fixed(0f, 2))
        assertEquals("0.05", fixed(0.05, 2))
        assertEquals("10.0", fixed(9.96, 1))
        assertEquals("NaN", fixed(Double.NaN, 1))
        assertEquals("-Infinity", fixed(Double.NEGATIVE_INFINITY, 1))
        for (v in listOf(1e9, 123456789012.345, -4.2e15, Double.MIN_VALUE, Float.MAX_VALUE.toDouble())) for (d in 0..3) check(v, d)
        check(1.23456789, 8)
    }

    @Test
    fun `readings use a true minus sign and zero has none`() {
        assertEquals("−0.50", fixedMinus(-0.5, 2))
        assertEquals("1.284", fixedMinus(1.2844, 3))
        assertEquals("0.0", fixedMinus(-0.04, 1))
        assertEquals("0", fixedMinus(-0.0, 0))
        assertEquals("−6", signed(-6))
        assertEquals("12", signed(12))
    }

    @Test
    fun `ids and status words are four upper hex digits`() {
        assertEquals("045E", hex4(0x045E))
        assertEquals("000A", hex4(0x000A))
        assertEquals("0000", hex4(0))
        assertEquals("FFFF", hex4(0xFFFF))
    }
}
