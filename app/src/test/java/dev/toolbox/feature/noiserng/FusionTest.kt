package dev.toolbox.feature.noiserng

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionTest {
    private val hash = ToeplitzHash(SEED)
    private val slots = BlockLayout.slots

    private fun data(seed: Int) = slots.associateWith { Random(seed + it.offset).nextBytes(it.bytes) }

    @Test
    fun `key is the hash xor the system random bytes`() {
        val fresh = Random(9).nextBytes(Bits256.BYTES + Fusion.FLIPS * 4)
        val trace = Fusion.run(hash, data(1)) { fresh.copyInto(it) }
        val whole = data(1).values.reduce { a, b -> a + b }
        assertEquals(hash.hash(whole, 0), trace.hash)
        assertEquals(trace.hash xor Bits256.of(fresh), trace.key)
        assertEquals(Bits256.ZERO, trace.stages.first())
        assertEquals(NoiseSource.entries.size + 1, trace.stages.size)
        assertEquals(Fusion.FLIPS, trace.flips.size)
    }

    @Test
    fun `missing blocks count as zeros`() {
        val some = data(2).filterKeys { it.source != NoiseSource.CAMERA }
        val zeroed = data(2).mapValues { (slot, d) -> if (slot.source == NoiseSource.CAMERA) ByteArray(d.size) else d }
        assertEquals(Fusion.run(hash, zeroed) { it.fill(0) }.key, Fusion.run(hash, some) { it.fill(0) }.key)
    }

    @Test
    fun `nothing at all still leaves the system random bytes`() {
        val fresh = Random(3).nextBytes(Bits256.BYTES + Fusion.FLIPS * 4)
        assertEquals(Bits256.of(fresh), Fusion.run(hash, emptyMap()) { fresh.copyInto(it) }.key)
    }

    @Test
    fun `the bound follows what is left`() {
        val trusted = setOf(NoiseSource.CAMERA, NoiseSource.MIC)
        assertEquals(FusionBound.SYSTEM, FusionBound.of(trusted, NoiseSource.entries.toSet(), systemCaptured = false))
        assertEquals(FusionBound.SENSORS, FusionBound.of(trusted, setOf(NoiseSource.CAMERA), systemCaptured = true))
        assertEquals(FusionBound.NONE, FusionBound.of(trusted, trusted, systemCaptured = true))
        // 不可信的源没被截获也不算数
        assertEquals(FusionBound.NONE, FusionBound.of(emptySet(), emptySet(), systemCaptured = true))
    }

    @Test
    fun `printing bits never prints their content`() {
        val trace = Fusion.run(hash, data(4)) { it.fill(1) }
        assertEquals("Bits256", trace.key.toString())
        assertTrue(trace.key.ones in 1..255)
        assertFalse(trace.key == trace.hash)
    }
}
