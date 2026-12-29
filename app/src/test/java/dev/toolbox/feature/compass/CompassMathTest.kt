package dev.toolbox.feature.compass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompassMathTest {

    @Test
    fun `interference outside 25 to 65 micro tesla`() {
        assertFalse(CompassMath.isInterference(25f))
        assertFalse(CompassMath.isInterference(47.3f))
        assertFalse(CompassMath.isInterference(65f))
        assertTrue(CompassMath.isInterference(24.9f))
        assertTrue(CompassMath.isInterference(65.1f))
        assertTrue(CompassMath.isInterference(0f))
        assertTrue(CompassMath.isInterference(400f))
    }

    @Test
    fun `true heading wraps across north`() {
        assertEquals(241.2f, CompassMath.trueHeading(247f, -5.8f), 1e-3f)
        assertEquals(355f, CompassMath.trueHeading(2f, -7f), 1e-3f)
        assertEquals(3f, CompassMath.trueHeading(358f, 5f), 1e-3f)
    }

    @Test
    fun `heading rounds without showing 360`() {
        assertEquals(0, CompassMath.roundHeading(359.6f))
        assertEquals(359, CompassMath.roundHeading(359.4f))
        assertEquals(0, CompassMath.roundHeading(-0.3f))
        assertEquals("247°", CompassMath.formatHeading(246.7f))
    }

    @Test
    fun `declination text`() {
        assertEquals("−5.8°", CompassMath.formatDeclination(-5.83f))
        assertEquals("+3.1°", CompassMath.formatDeclination(3.06f))
        assertEquals("0.0°", CompassMath.formatDeclination(-0.02f))
        assertEquals("47.3", CompassMath.formatField(47.26f))
    }

    @Test
    fun `non-finite input gives no reading instead of crashing`() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertNull(CompassMath.roundHeading(bad))
            assertEquals("—", CompassMath.formatHeading(bad))
            assertEquals("—", CompassMath.formatDeclination(bad))
            assertEquals("—", CompassMath.formatField(bad))
        }
    }

    @Test
    fun `pixels between two headings take the short way round`() {
        val oneDegree = CompassMath.pixelsBetween(359.5f, 0.5f)
        assertEquals(oneDegree, CompassMath.pixelsBetween(90f, 91f), 1e-2f)
        assertTrue(oneDegree > 158f * Math.toRadians(1.0).toFloat() * 3f)
        assertEquals(Float.POSITIVE_INFINITY, CompassMath.pixelsBetween(null, 0f), 0f)
        assertEquals(0f, CompassMath.pixelsBetween(null, null), 0f)
    }
}
