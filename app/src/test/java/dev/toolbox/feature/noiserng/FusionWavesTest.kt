package dev.toolbox.feature.noiserng

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionWavesTest {
    private val random = Random(12)
    private fun bits() = Bits256.of(random.nextBytes(Bits256.BYTES))
    private val trace = FusionTrace(listOf(Bits256.ZERO) + List(NoiseSource.entries.size) { bits() }, bits())
    private val waves = FusionWaves(trace)
    private val look = CellLook()

    @Test
    fun `the grid starts empty and ends as the hash`() {
        for (k in 0 until ToeplitzHash.OUT_BITS) {
            waves.read(k, 0f, look)
            assertEquals(0f, look.written, 0f)
            waves.read(k, 1f, look)
            assertEquals(trace.hash[k], look.bit)
            assertEquals(1f, look.written, 1e-3f)
            assertEquals(1f, look.width, 1e-3f)
            assertEquals(0f, look.dip, 2e-2f)
        }
    }

    @Test
    fun `cells never jump between frames`() {
        val before = CellLook()
        for (k in 0 until ToeplitzHash.OUT_BITS step 7) {
            waves.read(k, 0f, before)
            for (i in 1..FRAMES) {
                waves.read(k, i / FRAMES.toFloat(), look)
                assertTrue(kotlin.math.abs(look.width - before.width) < 0.35f)
                // 换颜色只在格子翻到最窄的时候
                if (look.bit != before.bit) assertTrue(minOf(look.width, before.width) < 0.25f)
                before.set(look.bit, look.width, look.written, look.dip)
            }
        }
    }

    @Test
    fun `every source pours at some point`() {
        for (lane in NoiseSource.entries.indices) assertTrue((0..100).any { FusionWaves.pouring(lane, it / 100f) })
        assertTrue((0..100).none { FusionWaves.pouring(NoiseFlow.SYSTEM, it / 100f) })
    }

    private companion object {
        /** 1.9 秒，60 帧。 */
        const val FRAMES = 114
    }
}
