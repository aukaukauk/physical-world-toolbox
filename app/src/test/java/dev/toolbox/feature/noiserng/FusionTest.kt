package dev.toolbox.feature.noiserng

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class FusionTest {
    private val hash = ToeplitzHash(SEED)
    private val slots = BlockLayout.slots

    private fun data(seed: Int) = slots.associateWith { Random(seed + it.offset).nextBytes(it.bytes) }

    @Test
    fun `key is the hash xor the system random bytes`() {
        val fresh = Random(9).nextBytes(Bits256.BYTES)
        val whole = data(1).values.reduce { a, b -> a + b }
        assertEquals(hash.hash(whole, 0) xor Bits256.of(fresh), Fusion.run(hash, data(1)) { fresh.copyInto(it) })
    }

    @Test
    fun `missing blocks count as zeros`() {
        val some = data(2).filterKeys { it.source != NoiseSource.CAMERA }
        val zeroed = data(2).mapValues { (slot, d) -> if (slot.source == NoiseSource.CAMERA) ByteArray(d.size) else d }
        assertEquals(Fusion.run(hash, zeroed) { it.fill(0) }, Fusion.run(hash, some) { it.fill(0) })
    }

    @Test
    fun `nothing at all still leaves the system random bytes`() {
        val fresh = Random(3).nextBytes(Bits256.BYTES)
        assertEquals(Bits256.of(fresh), Fusion.run(hash, emptyMap()) { fresh.copyInto(it) })
    }

    @Test
    fun `printing bits never prints their content`() {
        assertEquals("Bits256", Fusion.run(hash, data(4)) { it.fill(1) }.toString())
    }
}
