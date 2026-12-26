package dev.toolbox.feature.altitude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeakGeometryTest {

    @Test
    fun `sea level and summit are the two ends`() {
        assertEquals(PeakGeometry.SEA_LEVEL, PeakGeometry.spot(0.0)!!, 1e-6f)
        assertEquals(PeakGeometry.SUMMIT, PeakGeometry.spot(PeakGeometry.SUMMIT_METERS)!!, 1e-6f)
    }

    @Test
    fun `altitudes outside the picture stay on its edges`() {
        assertEquals(PeakGeometry.FLOOR, PeakGeometry.spot(-900.0)!!, 1e-6f)
        assertEquals(PeakGeometry.SUMMIT, PeakGeometry.spot(12_000.0)!!, 1e-6f)
    }

    @Test
    fun `negative altitudes are under water`() {
        val spots = listOf(-0.5, -28.0, -154.0, -430.0, PeakGeometry.FLOOR_METERS).map { PeakGeometry.spot(it)!! }
        assertTrue(spots.first() < PeakGeometry.SEA_LEVEL)
        assertTrue(spots.zipWithNext().all { (a, b) -> a > b })
        assertEquals(PeakGeometry.FLOOR, spots.last(), 1e-6f)
    }

    @Test
    fun `higher places sit higher and a quarter of the summit is halfway`() {
        val spots = listOf(0.0, 50.0, 500.0, 1_500.0, 3_650.0, 8_000.0).map { PeakGeometry.spot(it)!! }
        assertTrue(spots.zipWithNext().all { (a, b) -> a < b })
        val middle = (PeakGeometry.SEA_LEVEL + PeakGeometry.SUMMIT) / 2
        assertEquals(middle, PeakGeometry.spot(PeakGeometry.SUMMIT_METERS / 4)!!, 1e-6f)
    }

    @Test
    fun `no altitude no spot`() {
        assertNull(PeakGeometry.spot(null))
        assertNull(PeakGeometry.spot(Double.NaN))
        assertNull(PeakGeometry.spot(Double.POSITIVE_INFINITY))
    }
}
