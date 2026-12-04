package dev.toolbox.feature.compass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 磁干扰提示的回差：出了 25–65 μT 就显示，回到 27–63 μT 才收起。 */
class CompassInterferenceHysteresisTest {

    @Test
    fun showsOutsideTheRangeLikeBefore() {
        assertFalse(CompassMath.interference(47.3f, wasShown = false))
        assertFalse(CompassMath.interference(65f, wasShown = false))
        assertTrue(CompassMath.interference(65.1f, wasShown = false))
        assertTrue(CompassMath.interference(24.9f, wasShown = false))
    }

    @Test
    fun staysUntilWellInsideTheRange() {
        assertTrue(CompassMath.interference(64f, wasShown = true))
        assertTrue(CompassMath.interference(26f, wasShown = true))
        assertFalse(CompassMath.interference(63f, wasShown = true))
        assertFalse(CompassMath.interference(27f, wasShown = true))
        assertFalse(CompassMath.interference(47f, wasShown = true))
    }

    @Test
    fun noReadingHidesIt() {
        assertFalse(CompassMath.interference(null, wasShown = true))
        assertFalse(CompassMath.interference(Float.NaN, wasShown = true))
    }

    @Test
    fun jitterAtTheEdgeTogglesOnce() {
        val readings = listOf(60f, 64.8f, 65.3f, 64.6f, 65.2f, 64.1f, 65.6f, 63.5f, 66f)
        var shown = false
        var changes = 0
        for (r in readings) {
            val next = CompassMath.interference(r, shown)
            if (next != shown) changes++
            shown = next
        }
        assertEquals(1, changes)
        assertTrue(shown)
    }
}
