package dev.toolbox.feature.noiserng

import java.math.BigInteger
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToeplitzHashTest {

    /** 照定义一位一位算：`⊕ⱼ s[i + j] · x[j]`。 */
    private fun byDefinition(seed: ByteArray, input: ByteArray): BigInteger {
        var out = BigInteger.ZERO
        for (i in 0 until 256) {
            var bit = 0
            for (j in 0 until input.size * 8) bit = bit xor (seed.bit(i + j) and input.bit(j))
            if (bit == 1) out = out.setBit(255 - i)
        }
        return out
    }

    @Test
    fun `agrees with the definition used in the Lean proof`() {
        // 同一组输入和结果写在 proofs/EntropyFusion/Vector.lean 里，由 Lean 用定理里的 toeplitz 算过
        val seed = SEED.copyOf(96)
        val input = ByteArray(64) { (37 * it + 11).toByte() }
        val expected = BigInteger("853d9ca031294c959f3dd3740c4ac592deb5b3ce80f6949b016e4defa703bad2", 16)
        val key = ToeplitzHash(seed).hash(input, 0)
        assertEquals(expected, key.toBigInteger())
        assertEquals(listOf(14L), NoiseDraws.decode(DrawRequest.Integer(0, 99), key.toBigInteger()))
        assertEquals(listOf(711_352_622L - 1_000_000_000), NoiseDraws.decode(DrawRequest.Integer(-1_000_000_000, 1_000_000_000), key.toBigInteger()))
    }

    @Test
    fun `the whole input at full length matches the bit by bit definition`() {
        val input = Random(5).nextBytes(BlockLayout.inputBits / 8)
        assertEquals(byDefinition(SEED, input), ToeplitzHash(SEED).hash(input, 0).toBigInteger())
    }

    @Test
    fun `parts hashed at their offsets add up to the whole`() {
        val input = Random(6).nextBytes(BlockLayout.inputBits / 8)
        val hash = ToeplitzHash(SEED)
        val parts = BlockLayout.slots.fold(Bits256.ZERO) { acc, slot ->
            acc xor hash.hash(input.copyOfRange(slot.offset / 8, slot.offset / 8 + slot.bytes), slot.offset)
        }
        assertEquals(hash.hash(input, 0), parts)
    }

    @Test
    fun `a column is what one flipped input bit changes`() {
        val input = Random(7).nextBytes(300)
        val hash = ToeplitzHash(SEED)
        for (j in listOf(0, 1, 63, 64, 777, 2399)) {
            val other = input.copyOf()
            other[j / 8] = (other[j / 8].toInt() xor (0x80 ushr (j % 8))).toByte()
            assertEquals(hash.column(j), hash.hash(input, 0) xor hash.hash(other, 0))
        }
    }

    @Test
    fun `the last column reads up to the end of the seed`() {
        val last = ToeplitzHash(SEED).column(BlockLayout.inputBits - 1)
        for (i in 0 until 256) assertEquals(SEED.bit(BlockLayout.inputBits - 1 + i) == 1, last[i])
    }

    @Test
    fun `the published seed is the one the app ships`() {
        // 换种子等于换算法：证明要的是它和数据无关，定下来就不再改
        assertEquals(BlockLayout.seedBytes, SEED.size)
        assertEquals("7f4bba405a0afd1fd08b96d6e29f16d84e15273090a1735676ba3622dd0a3ed0", hex(MessageDigest.getInstance("SHA-256").digest(SEED)))
    }

    @Test
    fun `the layout meets what the proof asks for`() {
        val trusted = BlockLayout.slots.filter { it.source.counts }
        // public_seed：至多 16 块可信数据，每块过没过算泄露的信息，至多 2^16 种
        assertTrue(trusted.size <= 16)
        // 每块至少 512 位熵
        for (slot in trusted) {
            assertTrue(slot.source.name, slot.source.designMilli.toLong() * slot.source.blockSymbols >= NoiseParams.BLOCK_ENTROPY_BITS * 1000L)
        }
        // 块和块不重叠，一块接一块
        var next = 0
        for (slot in BlockLayout.slots) {
            assertEquals(next, slot.offset)
            next += slot.bytes * 8
        }
        assertEquals(next, BlockLayout.inputBits)
    }
}
