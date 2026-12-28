package dev.toolbox.feature.level

import dev.toolbox.core.measure.Tilt
import dev.toolbox.ui.haptics.ArrivalDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 调平触感的判定：进入用和反色同一个 isLevel，离开要到 1° 以外。 */
class LevelHapticTest {

    private fun state(total: Float) = LevelUiState(tilt = Tilt(total, 0f, total))

    /** 立着：平放的总倾角是 90°，判定只看边的坡度。 */
    private fun upright(roll: Float) =
        LevelUiState(mode = LevelMode.UPRIGHT, tilt = Tilt(0f, 90f, 90f), upright = UprightTilt(roll, 20f, 1))

    @Test
    fun enterAndLeaveHaveAGap() {
        assertTrue(state(0.4f).isLevel)
        assertFalse(state(0.4f).farFromLevel)
        // 0.5–1.0°：既不算水平，也不算离开
        assertFalse(state(0.7f).isLevel)
        assertFalse(state(0.7f).farFromLevel)
        assertTrue(state(1.0f).farFromLevel)
        assertTrue(upright(-0.4f).isLevel)
        assertFalse(upright(-0.7f).isLevel || upright(-0.7f).farFromLevel)
        assertTrue(upright(-1.2f).farFromLevel)
        // 屏幕朝下：没有读数，不算水平，算离开
        val down = state(0f).copy(mode = LevelMode.FACE_DOWN)
        assertTrue(down.farFromLevel)
        assertFalse(down.isLevel || down.canZero)
        // 还没有读数
        assertFalse(LevelUiState().farFromLevel)
        assertFalse(LevelUiState().isLevel)
    }

    @Test
    fun neverBothLevelAndFar() {
        var t = 0f
        while (t < 3f) {
            val s = state(t)
            assertFalse("$t", s.isLevel && s.farFromLevel)
            t += 0.01f
        }
    }

    @Test
    fun noiseAroundHalfADegreeVibratesOnce() {
        val d = ArrivalDetector()
        val ms = 1_000_000L
        val readings = listOf(5f, 2f, 0.3f, 0.6f, 0.4f, 0.55f, 0.35f, 0.8f, 0.2f)
        val fired = readings.mapIndexed { i, total ->
            val s = state(total)
            d.update(s.isLevel, s.farFromLevel, i * 300 * ms)
        }.count { it }
        assertEquals(1, fired)
    }
}
