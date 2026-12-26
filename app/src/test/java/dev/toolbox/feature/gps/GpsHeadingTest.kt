package dev.toolbox.feature.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpsHeadingTest {

    @Test
    fun `headings fall into eight octants`() {
        assertEquals(0, GpsFormat.octant(0f))
        assertEquals(0, GpsFormat.octant(350f))
        assertEquals(2, GpsFormat.octant(87f))
        assertEquals(7, GpsFormat.octant(-45f))
        assertNull(GpsFormat.octant(Float.NaN))
    }

    @Test
    fun `speed is written in km per hour`() {
        assertEquals("4.7", GpsFormat.kmh(1.3f))
        assertNull(GpsFormat.kmh(-1f))
        assertNull(GpsFormat.kmh(Float.NaN))
    }
}
