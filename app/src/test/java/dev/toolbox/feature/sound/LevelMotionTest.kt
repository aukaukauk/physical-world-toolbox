package dev.toolbox.feature.sound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 电平条走到哪了。 */
class LevelMotionTest {

    @Test
    fun levelBarFollowsFromWhereItIs() {
        val level = LevelMotion(SoundMath.LEVEL_BAR_LOW_DB)
        assertEquals(0, level.lit)
        assertTrue(level.approach(SoundMath.LEVEL_BAR_HIGH_DB, 0f))
        assertEquals(0, level.lit)
        assertTrue(level.approach(SoundMath.LEVEL_BAR_HIGH_DB, 0.5f))
        assertEquals(SoundMath.LEVEL_SEGMENTS / 2, level.lit)
        // 半路上没有信号了：从一半往回落，落到底全灭
        assertTrue(level.approach(SoundMath.LEVEL_BAR_LOW_DB, 0.5f))
        assertEquals(SoundMath.LEVEL_SEGMENTS / 4, level.lit)
        assertFalse(level.approach(SoundMath.LEVEL_BAR_LOW_DB, 1f))
        assertEquals(0, level.lit)
    }
}
