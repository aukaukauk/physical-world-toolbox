package dev.toolbox.feature.noiserng

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseDrawsTest {

    /** 按顺序给出 [patterns]，每次正好 [k] 位。 */
    private class PatternSource(private val patterns: LongArray, private val k: Int) : BitSource {
        private var next = 0
        override val availableBits: Int get() = (patterns.size - next) * k

        override fun take(bits: Int): Long? {
            if (bits == 0) return 0
            assertEquals(k, bits)
            if (next == patterns.size) return null
            return patterns[next++]
        }
    }

    @Test
    fun `every pattern is accepted at most once and nothing is folded`() {
        for (n in (1..64) + listOf(100, 1000)) {
            val k = NoiseDraws.bitsFor(n.toLong())
            assertEquals((n - 1).toString(2).length.takeIf { n > 1 } ?: 0, k)
            if (n == 1) continue
            val source = PatternSource(LongArray(1 shl k) { it.toLong() }, k)
            val accepted = mutableListOf<Long>()
            var rejections = 0
            while (true) {
                val p = PendingDraw(DrawRequest.Integer(0, n - 1))
                val done = p.advance(source)
                rejections += p.rejections
                if (!done) break
                accepted += p.result(accepted.size + 1).values.single()
            }
            assertEquals((0L until n.toLong()).toList(), accepted)
            assertEquals((1 shl k) - n, rejections)
        }
    }

    @Test
    fun `a single possibility takes no bits`() {
        val p = PendingDraw(DrawRequest.Integer(7, 7))
        assertTrue(p.advance(BitBuffer()))
        val r = p.result(1)
        assertEquals(listOf(7L), r.values)
        assertEquals(0L, r.bitsUsed)
    }

    @Test
    fun `fair dice from the test bits`() {
        val source = TestBits.source(240_400) as ArraySource
        val counts = IntArray(6)
        var rejections = 0
        repeat(60_000) {
            val p = PendingDraw(DrawRequest.Dice(6, 1))
            assertTrue(p.advance(source))
            rejections += p.rejections
            counts[(p.result(it + 1).values.single() - 1).toInt()]++
        }
        assertEquals(listOf(9867, 9797, 10018, 10053, 10178, 10087), counts.toList())
        assertEquals(20_101, rejections)
        assertEquals(240_303, source.position)
        val chi2 = counts.sumOf { (it - 10_000.0) * (it - 10_000.0) / 10_000.0 }
        assertTrue(chi2 < 20.52)
    }

    @Test
    fun `average bits per draw`() {
        assertEquals(4.0, NoiseDraws.averageBits(6), 1e-3)
        assertEquals(8.0, NoiseDraws.averageBits(20), 1e-3)
        assertEquals(8.96, NoiseDraws.averageBits(100), 1e-3)
        assertEquals(6.4, NoiseDraws.averageBits(10), 1e-3)
        assertEquals(5.333, NoiseDraws.averageBits(12), 1e-3)
        assertEquals(33.286, NoiseDraws.averageBits(2_000_000_001), 1e-3)
        assertEquals(2.0, NoiseDraws.averageBits(4), 1e-12)
        assertEquals(3.0, NoiseDraws.averageBits(8), 1e-12)
        assertEquals(0.0, NoiseDraws.averageBits(1), 0.0)
        assertEquals(12.0, NoiseDraws.averageBits(DrawRequest.Dice(6, 3)), 1e-3)
        assertEquals(256.0, NoiseDraws.averageBits(DrawRequest.Hex(32)), 1e-12)
    }

    private fun block(seed: Int) = ByteArray(NoiseParams.BLOCK_BYTES) { (seed * 31 + it * 7).toByte() }

    @Test
    fun `a draw waits for bits and finishes when a block arrives`() {
        val buffer = BitBuffer()
        buffer.offer(block(1))
        repeat(254) { buffer.take(1) }
        assertEquals(2, buffer.availableBits)
        val p = PendingDraw(DrawRequest.Dice(6, 3))
        assertFalse(p.advance(buffer))
        assertEquals(0L, p.bitsUsed)
        assertEquals(2, buffer.availableBits)
        assertEquals(7, p.shortfall(buffer.availableBits))
        buffer.offer(block(2))
        assertTrue(p.advance(buffer))
        val values = p.result(1).values
        assertEquals(3, values.size)
        assertTrue(values.all { it in 1L..6L })
    }

    @Test
    fun `cancelled bits are not reused`() {
        val buffer = BitBuffer()
        buffer.offer(block(1))
        val p = PendingDraw(DrawRequest.Hex(64))
        assertFalse(p.advance(buffer))
        assertEquals(256L, p.bitsUsed)
        p.discard()
        val second = block(2)
        buffer.offer(second.copyOf())
        val q = PendingDraw(DrawRequest.Hex(32))
        assertTrue(q.advance(buffer))
        assertEquals(second.map { it.toLong() and 0xFF }, q.result(1).values)
    }

    @Test
    fun `coin heads is a one bit`() {
        val p = PendingDraw(DrawRequest.Coin)
        assertTrue(p.advance(ArraySource(intArrayOf(1))))
        assertEquals(listOf(1L), p.result(1).values)
        assertEquals(1L, p.bitsUsed)
    }

    @Test
    fun `integers are offset by the minimum`() {
        // 跨度 11 → 4 位：先给 15（重抽），再给 3
        val p = PendingDraw(DrawRequest.Integer(-5, 5))
        assertTrue(p.advance(ArraySource(intArrayOf(1, 1, 1, 1, 0, 0, 1, 1))))
        val r = p.result(9)
        assertEquals(listOf(-2L), r.values)
        assertEquals(8L, r.bitsUsed)
        assertEquals(1, r.rejections)
        assertEquals(9, r.number)
    }
}
