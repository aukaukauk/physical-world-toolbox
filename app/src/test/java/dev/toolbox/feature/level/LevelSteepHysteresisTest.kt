package dev.toolbox.feature.level

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「太斜了」的回差：过了 45° 才出现，回到 43.5° 以内才消失；在 45° 附近抖动时不来回开合。 */
class LevelSteepHysteresisTest {

    @Test
    fun entersAboveRangeAndLeavesBelowTheGap() {
        assertFalse(LevelMath.tooSteep(45f, wasSteep = false))
        assertTrue(LevelMath.tooSteep(45.1f, wasSteep = false))
        // 已经超出：回到 45° 以内还不算回来
        assertTrue(LevelMath.tooSteep(44f, wasSteep = true))
        assertTrue(LevelMath.tooSteep(43.6f, wasSteep = true))
        assertFalse(LevelMath.tooSteep(43.5f, wasSteep = true))
        assertFalse(LevelMath.tooSteep(10f, wasSteep = true))
    }

    @Test
    fun noiseAroundTheRangeTogglesOnce() {
        val readings = listOf(40f, 44.8f, 45.3f, 44.6f, 45.2f, 44.4f, 45.4f, 44.1f, 46f, 44f)
        var steep = false
        var changes = 0
        for (r in readings) {
            val next = LevelMath.tooSteep(r, steep)
            if (next != steep) changes++
            steep = next
        }
        assertEquals(1, changes)
        assertTrue(steep)
    }

    @Test
    fun nanIsNotSteep() {
        assertFalse(LevelMath.tooSteep(Float.NaN, wasSteep = false))
        assertFalse(LevelMath.tooSteep(Float.NaN, wasSteep = true))
    }
}
