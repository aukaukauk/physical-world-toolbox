package dev.toolbox.feature.noiserng

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseStatsTest {

    private fun stats(bits: IntArray): BitStats = BitStats.of(ByteArray(bits.size) { bits[it].toByte() }, bits.size)

    @Test
    fun `all zeros is obviously biased`() {
        val s = stats(IntArray(4096)) as BitStats.Ready
        assertEquals(0, s.ones)
        assertEquals(-64.0, s.z1, 1e-9)
        assertNull(s.zRuns)
        assertEquals(15360.0, s.chi2, 1e-9)
        assertEquals(74.716, s.zChi, 1e-3)
        assertTrue(s.biased)
    }

    @Test
    fun `alternating bits fail the runs test`() {
        val s = stats(IntArray(4096) { it % 2 }) as BitStats.Ready
        assertEquals(0.0, s.z1, 1e-12)
        assertEquals(4096, s.runs)
        assertEquals(63.977, s.zRuns!!, 1e-3)
        assertEquals(15360.0, s.chi2, 1e-9)
        assertTrue(s.biased)
    }

    @Test
    fun `test bits show no bias`() {
        val s = stats(TestBits.bits(4096)) as BitStats.Ready
        assertEquals(2062, s.ones)
        assertEquals(0.4375, s.z1, 1e-9)
        assertEquals(2115, s.runs)
        assertEquals(2.0658, s.zRuns!!, 1e-3)
        assertEquals(10.15625, s.chi2, 1e-9)
        assertEquals(-0.8797, s.zChi, 1e-3)
        assertFalse(s.biased)
    }

    @Test
    fun `too few bits`() {
        assertEquals(BitStats.TooFew(1023), stats(IntArray(1023)))
        assertTrue(stats(IntArray(1024)) is BitStats.Ready)
    }

    @Test
    fun `von neumann keeps one of each unequal pair`() {
        assertArrayEquals(intArrayOf(0, 1, 0), VonNeumann.debias(intArrayOf(0, 1, 1, 0, 0, 0, 1, 1, 0, 1)))
    }

    @Test
    fun `ring keeps the latest bits in order`() {
        val ring = BitRing(8)
        intArrayOf(1, 1, 0, 1, 0, 0, 1, 0, 1, 1).forEach(ring::add)
        assertEquals(8, ring.size)
        assertArrayEquals(byteArrayOf(0, 1, 0, 0, 1, 0, 1, 1), ring.copyBits())
        ring.clear()
        assertEquals(0, ring.size)
        assertArrayEquals(ByteArray(0), ring.copyBits())
    }

    @Test
    fun `map packs the last 256 bits oldest first`() {
        val ring = BitRing()
        // 先放 300 个 0，再放 1 和 255 个 0：最后 256 位里只有最早的那一位是 1
        repeat(300) { ring.add(0) }
        ring.add(1)
        repeat(255) { ring.add(0) }
        val view = ring.view()
        assertEquals(256, view.mapBits)
        assertEquals(Long.MIN_VALUE, view.map[0])
        assertEquals(0L, view.map[1] or view.map[2] or view.map[3])
        assertEquals(1, view.mapOnes)
        ring.add(1)
        val next = ring.recentMap()
        assertEquals(0L, next[0])
        assertEquals(1L, next[3])
    }

    @Test
    fun `slots past the filled bits are empty, not zero`() {
        val ring = BitRing()
        ring.addBytes(byteArrayOf(0xA0.toByte()))
        val view = ring.view()
        val slots = (0 until NoiseParams.MAP_BITS).map(view::slot)
        val z = MapSlot.ZERO
        assertEquals(listOf(MapSlot.ONE, z, MapSlot.ONE, z, z, z, z, z), slots.take(8))
        assertTrue(slots.drop(8).all { it == MapSlot.EMPTY })
        assertTrue((0 until NoiseParams.MAP_BITS).all { BitView.EMPTY.slot(it) == MapSlot.EMPTY })
        // 满 256 位就没有空格子了
        repeat(300) { ring.add(0) }
        ring.add(1)
        val full = ring.view()
        assertEquals(MapSlot.ONE, full.slot(NoiseParams.MAP_BITS - 1))
        assertEquals(MapSlot.ZERO, full.slot(NoiseParams.MAP_BITS - 2))
        assertTrue((0 until NoiseParams.MAP_BITS).none { full.slot(it) == MapSlot.EMPTY })
    }

    @Test
    fun `bytes unfold high bit first`() {
        val ring = BitRing()
        ring.addBytes(byteArrayOf(0xA0.toByte()))
        assertArrayEquals(byteArrayOf(1, 0, 1, 0, 0, 0, 0, 0), ring.copyBits())
        val view = ring.view()
        assertEquals(8, view.mapBits)
        assertEquals(0xA0L shl 56, view.map[0])
        assertEquals(BitStats.TooFew(8), view.stats)
    }
}
