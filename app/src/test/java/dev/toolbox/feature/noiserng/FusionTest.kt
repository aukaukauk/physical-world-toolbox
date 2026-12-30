package dev.toolbox.feature.noiserng

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FusionTest {
    private val hash = ToeplitzHash(SEED)
    private val slots = BlockLayout.slots

    private fun data(seed: Int) = slots.associateWith { Random(seed + it.offset).nextBytes(it.bytes) }

    @Test
    fun `key is the hash xor the system random bytes`() {
        val fresh = Random(9).nextBytes(Bits256.BYTES)
        val trace = Fusion.run(hash, data(1)) { fresh.copyInto(it) }
        val whole = data(1).values.reduce { a, b -> a + b }
        assertEquals(hash.hash(whole, 0), trace.hash)
        assertEquals(trace.hash xor Bits256.of(fresh), trace.key)
        assertEquals(Bits256.ZERO, trace.stages.first())
        assertEquals(NoiseSource.entries.size + 1, trace.stages.size)
    }

    @Test
    fun `missing blocks count as zeros`() {
        val some = data(2).filterKeys { it.source != NoiseSource.CAMERA }
        val zeroed = data(2).mapValues { (slot, d) -> if (slot.source == NoiseSource.CAMERA) ByteArray(d.size) else d }
        assertEquals(Fusion.run(hash, zeroed) { it.fill(0) }.key, Fusion.run(hash, some) { it.fill(0) }.key)
    }

    @Test
    fun `nothing at all still leaves the system random bytes`() {
        val fresh = Random(3).nextBytes(Bits256.BYTES)
        assertEquals(Bits256.of(fresh), Fusion.run(hash, emptyMap()) { fresh.copyInto(it) }.key)
    }

    @Test
    fun `a stand-in shows which sources were mixed and nothing of the bits`() {
        val real = Fusion.run(hash, data(5).filterKeys { it.source != NoiseSource.CAMERA }) { it.fill(7) }
        val random = Random(6)
        val drawn = real.standIn { Bits256.of(random.nextBytes(Bits256.BYTES)) }
        for (i in 1 until real.stages.size) {
            assertEquals(real.stages[i] == real.stages[i - 1], drawn.stages[i] == drawn.stages[i - 1])
        }
        assertFalse(drawn.hash == real.hash || drawn.key == real.key)
        assertFalse(drawn.hash xor drawn.key == real.hash xor real.key)
    }

    @Test
    fun `printing bits never prints their content`() {
        val trace = Fusion.run(hash, data(4)) { it.fill(1) }
        assertEquals("Bits256", trace.key.toString())
        assertFalse(trace.key == trace.hash)
    }
}
