package dev.toolbox.feature.altitude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerrainProfileTest {

    private fun profile(vararg hpa: Float) = TerrainProfile(TrendSnapshot(LongArray(hpa.size) { it * 1_000L }, hpa))

    @Test
    fun `falling pressure means rising ground`() {
        val p = profile(1013f, 1012f)
        assertTrue(p.value(1, pressure = false) > p.value(0, pressure = false))
        assertEquals(1012f, p.value(1, pressure = true), 0f)
    }

    @Test
    fun `small wobbles stay small and big climbs fit`() {
        val still = profile(1013.00f, 1013.02f, 1013.01f).range(60_000, pressure = false, minSpan = 12f)!!
        assertEquals(12f, still.span, 0f)
        val climb = profile(1013f, 1003f)
        val range = climb.range(60_000, pressure = false, minSpan = 12f)!!
        val low = range.fraction(climb.value(0, pressure = false))
        val high = range.fraction(climb.value(1, pressure = false))
        assertTrue(low > 0f && low < 0.1f && high > 0.9f && high < 1f)
    }

    @Test
    fun `only the visible window sets the range`() {
        val p = profile(900f, 1013f, 1013f)
        assertEquals(1.5f, p.range(1_000, pressure = true, minSpan = 1.5f)!!.span, 0f)
        assertNull(profile().range(1_000, pressure = true, minSpan = 1f))
    }

    @Test
    fun `values between two points are interpolated and gaps are skipped`() {
        val p = profile(1010f, 1012f, Float.NaN, 1016f)
        assertEquals(1011f, p.valueAt(500, pressure = true)!!, 1e-3f)
        assertEquals(1014f, p.valueAt(2_000, pressure = true)!!, 1e-3f)
        assertEquals(1016f, p.valueAt(9_000, pressure = true)!!, 0f)
        assertEquals(1010f, p.valueAt(-5, pressure = true)!!, 0f)
        assertNull(profile().valueAt(0, pressure = true))
    }

    @Test
    fun `recent history is fine grained and long history coarse`() {
        val h = TrendHistory()
        for (s in 0..60) h.add(s * 1_000_000_000L, 1013f)
        assertTrue(h.snapshot().size >= 60)
        for (s in 61..1_200) h.add(s * 1_000_000_000L, 1013f)
        assertTrue(h.snapshot().size in 110..130)
        assertTrue(h.snapshot().spanMillis > 1_100_000)
    }
}
