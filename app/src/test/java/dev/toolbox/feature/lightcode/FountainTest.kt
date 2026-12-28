package dev.toolbox.feature.lightcode

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FountainTest {

    private fun splitMix(seed: Long, count: Int): List<Long> {
        var state = seed
        return List(count) {
            state += FountainCoefficients.GOLDEN
            FountainCoefficients.mix(state)
        }
    }

    @Test
    fun `splitmix64 matches the reference outputs for seed zero`() {
        assertEquals(
            listOf(0xE220A8397B1DCDAFuL.toLong(), 0x6E789E6AA1B965F4uL.toLong(), 0x06C45D188009454FuL.toLong()),
            splitMix(0, 3),
        )
    }

    @Test
    fun `coefficients are pinned by a golden value`() {
        val coef = FountainCoefficients.of(sessionId = 0x1234, seq = 100, k = 70)
        assertArrayEquals(longArrayOf(0xF72ACC84FD181E0FuL.toLong(), 0x31L), coef)
    }

    @Test
    fun `the first k frames are the blocks themselves`() {
        val k = 130
        for (seq in 0 until k) {
            val coef = FountainCoefficients.of(9, seq.toLong(), k)
            assertEquals(seq, FountainCoefficients.lowestBit(coef))
            assertEquals(1, coef.sumOf { java.lang.Long.bitCount(it) })
        }
    }

    @Test
    fun `with one block every frame is that block`() {
        for (seq in listOf(0L, 1L, 2L, 99L, 0xFFFFFFFFL)) {
            assertArrayEquals(longArrayOf(1L), FountainCoefficients.of(3, seq, 1))
        }
    }

    @Test
    fun `random coefficients never set bits past k and are never empty`() {
        for (k in listOf(2, 63, 64, 65, 70, 200)) {
            for (seq in k.toLong() until k + 300L) {
                val coef = FountainCoefficients.of(0xBEEF, seq, k)
                assertTrue(coef.any { it != 0L })
                for (bit in k until coef.size * 64) assertFalse(FountainCoefficients.testBit(coef, bit))
            }
        }
    }

    private fun stream(size: Int, seed: Int = 1) = Random(seed).nextBytes(size)

    private fun decodeWith(data: ByteArray, blockSize: Int, seqs: Sequence<Long>): Pair<ByteArray, Int> {
        val encoder = FountainEncoder(data, blockSize, sessionId = 0x5A5A)
        val decoder = FountainDecoder(encoder.k, blockSize, 0x5A5A)
        var used = 0
        for (seq in seqs) {
            used++
            decoder.offer(seq, encoder.payload(seq))
            if (decoder.complete) break
        }
        assertTrue("did not finish after $used frames", decoder.complete)
        return decoder.solve(data.size) to used
    }

    @Test
    fun `the first k frames alone are enough`() {
        val data = stream(1000)
        val (out, used) = decodeWith(data, 64, generateSequence(0L) { it + 1 })
        assertArrayEquals(data, out)
        assertEquals(16, used)
    }

    @Test
    fun `losing thirty percent of frames costs only a few extra`() {
        val data = stream(200 * 50, seed = 7)
        val k = 200
        val drop = Random(30)
        val seqs = generateSequence(0L) { it + 1 }.filter { drop.nextDouble() >= 0.3 }
        val (out, used) = decodeWith(data, 50, seqs)
        assertArrayEquals(data, out)
        assertTrue("used $used frames", used <= k + 12)
    }

    @Test
    fun `random frames alone recover the data`() {
        for (k in listOf(1, 2, 64, 65, 200)) {
            val data = stream(k * 20 - 3, seed = k)
            val (out, used) = decodeWith(data, 20, generateSequence(k.toLong()) { it + 1 })
            assertArrayEquals("k = $k", data, out)
            assertTrue("k = $k used $used", used <= k + 20)
        }
    }

    @Test
    fun `a repeated frame is a duplicate and does not raise the rank`() {
        val data = stream(500)
        val encoder = FountainEncoder(data, 50, sessionId = 1)
        val decoder = FountainDecoder(encoder.k, 50, 1)
        assertEquals(FountainOffer.USEFUL, decoder.offer(20, encoder.payload(20)))
        assertEquals(FountainOffer.DUPLICATE, decoder.offer(20, encoder.payload(20)))
        assertEquals(1, decoder.rank)
        assertEquals(FountainOffer.USEFUL, decoder.offer(3, encoder.payload(3)))
        assertEquals(2, decoder.rank)
    }

    @Test
    fun `the last block is zero padded and trimmed on the way out`() {
        val data = stream(33)
        val encoder = FountainEncoder(data, 16, sessionId = 2)
        assertEquals(3, encoder.k)
        assertArrayEquals(data.copyOfRange(32, 33) + ByteArray(15), encoder.payload(2))
        val (out, _) = decodeWith(data, 16, generateSequence(0L) { it + 1 })
        assertArrayEquals(data, out)
    }

    @Test
    fun `the largest file survives losing a third of the frames`() {
        val data = Random(4).nextBytes(TransferContainer.MAX_DATA_BYTES)
        val stream = TransferContainer.pack(TransferContent.File("big.bin", data))!!
        val encoder = FountainEncoder(stream, LightCodeFormat.blockSize, 9)
        val decoder = FountainDecoder(encoder.k, encoder.blockSize, 9)
        var seq = 0L
        while (!decoder.complete) {
            if (seq % 3 != 0L) decoder.offer(seq, encoder.payload(seq))
            seq++
            assertTrue(seq < encoder.k * 2L)
        }
        val content = TransferContainer.unpack(decoder.solve(stream.size)) as TransferContent.File
        assertArrayEquals(data, content.data)
    }

    @Test
    fun `payloads are the byte-wise xor of the chosen blocks for any block size`() {
        for (blockSize in listOf(16, 21, 1413)) {
            val stream = Random(blockSize).nextBytes(blockSize * 9 - 5)
            val encoder = FountainEncoder(stream, blockSize, sessionId = 77)
            val padded = stream.copyOf(9 * blockSize)
            for (seq in 0L until 40L) {
                val coef = FountainCoefficients.of(77, seq, 9)
                val expected = ByteArray(blockSize) { b ->
                    (0 until 9).filter { FountainCoefficients.testBit(coef, it) }.fold(0) { sum, i -> sum xor padded[i * blockSize + b].toInt() }.toByte()
                }
                assertArrayEquals("block $blockSize seq $seq", expected, encoder.payload(seq))
            }
        }
    }
}
