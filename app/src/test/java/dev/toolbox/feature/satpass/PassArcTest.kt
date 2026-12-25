package dev.toolbox.feature.satpass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassArcTest {

    @Test
    fun `the arc is lower for a lower pass but never flat`() {
        assertEquals(1f, PassArc.apex(90.0), 1e-6f)
        assertEquals(0.75f, PassArc.apex(45.0), 1e-6f)
        assertEquals(0.5f, PassArc.apex(0.0), 1e-6f)
        assertEquals(0.5f, PassArc.apex(-2.0), 1e-6f)
    }

    @Test
    fun `progress runs from rise to set and is absent outside`() {
        assertNull(PassArc.progress(1_000L, 5_000L, 999L))
        assertEquals(0f, PassArc.progress(1_000L, 5_000L, 1_000L)!!, 0f)
        assertEquals(0.25f, PassArc.progress(1_000L, 5_000L, 2_000L)!!, 1e-6f)
        assertEquals(1f, PassArc.progress(1_000L, 5_000L, 5_000L)!!, 0f)
        assertNull(PassArc.progress(1_000L, 5_000L, 5_001L))
        assertNull(PassArc.progress(1_000L, 1_000L, 1_000L))
    }

    @Test
    fun `height is zero at both ends and one at the top`() {
        assertEquals(0f, PassArc.height(0f), 1e-6f)
        assertEquals(1f, PassArc.height(PassArc.TOP), 1e-6f)
        assertEquals(0f, PassArc.height(1f), 1e-6f)
    }

    @Test
    fun `the craft climbs, levels off and descends`() {
        val up = PassArc.tilt(0.1f, 300f, 100f)
        val down = PassArc.tilt(0.9f, 300f, 100f)
        assertTrue(up < -30f)
        assertEquals(0f, PassArc.tilt(PassArc.TOP, 300f, 100f), 1e-3f)
        assertEquals(-up, down, 1e-3f)
    }
}
