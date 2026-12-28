package dev.toolbox.feature.noiserng

import java.math.BigInteger
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseDrawsTest {
    private fun big(v: Long) = BigInteger.valueOf(v)
    private val key = BigInteger(256, java.util.Random(1))

    @Test
    fun `one integer is the key modulo the range`() {
        val r = DrawRequest.Integer(-5, 5)
        assertEquals(big(11), r.outcomes)
        for (k in 0L..30) assertEquals(listOf(k % 11 - 5), NoiseDraws.decode(r, big(k)))
        assertEquals(listOf((key.mod(big(11))).toLong() - 5), NoiseDraws.decode(r, key))
    }

    @Test
    fun `only the remainder by all outcomes matters`() {
        for (r in listOf(DrawRequest.Integer(1, 9, 3), DrawRequest.Password(6, PasswordCharset.SYMBOLS), DrawRequest.Coin)) {
            assertEquals(NoiseDraws.decode(r, key.mod(r.outcomes)), NoiseDraws.decode(r, key))
        }
    }

    @Test
    fun `several integers hit every ordered pick exactly once`() {
        val r = DrawRequest.Integer(1, 6, 3)
        assertEquals(big(120), r.outcomes)
        val all = (0L until 120).map { NoiseDraws.decode(r, big(it)) }
        assertEquals(120, all.toSet().size)
        assertTrue(all.all { v -> v.toSet().size == 3 && v.all { it in 1..6 } })
    }

    @Test
    fun `how many integers fit`() {
        assertEquals(1, DrawRequest.Integer.maxCount(7, 7))
        assertEquals(2, DrawRequest.Integer.maxCount(0, 1))
        assertEquals(10, DrawRequest.Integer.maxCount(1, 100))
        // 31 位一个：192 位里放得下 6 个
        assertEquals(6, DrawRequest.Integer.maxCount(-1_000_000_000, 1_000_000_000))
        assertTrue(DrawRequest.Integer(-1_000_000_000, 1_000_000_000, 6).outcomes.bitLength() <= NoiseParams.OUTCOME_BITS)
        assertThrows(IllegalArgumentException::class.java) { DrawRequest.Integer(0, 1, 3) }
        assertThrows(IllegalArgumentException::class.java) { DrawRequest.Integer(2, 1) }
    }

    @Test
    fun `passwords stay inside the size the bound was worked out for`() {
        for (c in PasswordCharset.entries) {
            assertTrue(DrawRequest.Password(NoiseParams.PASSWORD_MAX, c).outcomes.bitLength() <= NoiseParams.OUTCOME_BITS)
            assertEquals(c.chars.length, c.chars.toSet().size)
        }
        assertTrue(PasswordCharset.SYMBOLS.chars.none { it in "0O1lI" })
    }

    @Test
    fun `a full length key is just the 256 bits`() {
        val values = NoiseDraws.decode(DrawRequest.Hex(32), key)
        val back = values.foldRight(BigInteger.ZERO) { v, acc -> acc.shiftLeft(8) + big(v) }
        assertEquals(key, back)
    }

    @Test
    fun `reading row by row ends at the result`() {
        val r = DrawRequest.Integer(1, 100)
        val k = Bits256.of(Random(8).nextBytes(32))
        val steps = NoiseDraws.steps(r, k)
        assertEquals(NoiseDraws.ROWS, steps.size)
        assertEquals(NoiseDraws.decode(r, k.toBigInteger()), steps.last())
        // 第一行读完就是前 16 位除以 100 的余数
        assertEquals(listOf(k.toBigInteger().shiftRight(240).mod(big(100)).toLong() + 1), steps.first())
    }

    @Test
    fun `coin is the last bit`() {
        assertEquals(listOf(1L), NoiseDraws.decode(DrawRequest.Coin, big(3)))
        assertEquals(listOf(0L), NoiseDraws.decode(DrawRequest.Coin, big(4)))
    }
}
