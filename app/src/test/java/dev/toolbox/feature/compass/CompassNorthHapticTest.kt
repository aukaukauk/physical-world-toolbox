package dev.toolbox.feature.compass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CompassNorthHapticTest {

    @Test
    fun northOffsetIsSigned() {
        assertEquals(0f, CompassMath.northOffset(0f)!!, 1e-4f)
        assertEquals(10f, CompassMath.northOffset(10f)!!, 1e-4f)
        assertEquals(-0.3f, CompassMath.northOffset(359.7f)!!, 1e-3f)
        assertEquals(180f, CompassMath.northOffset(180f)!!, 1e-4f)
        assertEquals(-90f, CompassMath.northOffset(270f)!!, 1e-4f)
        assertNull(CompassMath.northOffset(Float.NaN))
    }

    @Test
    fun enterMatchesTheZeroDegreeReading() {
        // 进入区间里的方向角都显示「0°」
        var h = -0.49f
        while (h < 0.49f) {
            val heading = (h + 360f) % 360f
            assertTrue("$heading", abs(CompassMath.northOffset(heading)!!) < CompassMath.NORTH_ENTER_DEGREES)
            assertEquals("$heading", 0, CompassMath.roundHeading(heading))
            h += 0.01f
        }
    }
}
