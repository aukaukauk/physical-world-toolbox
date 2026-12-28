package dev.toolbox.feature.sound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 电平条和频谱柱走到哪了：从画着的样子起步，没动就说没动。 */
class BarMotionTest {

    private fun BarMotion.heights() = List(size) { this[it] }

    @Test
    fun barsStartAtZeroAndReachTheTarget() {
        val bars = BarMotion(3)
        assertEquals(listOf(0f, 0f, 0f), bars.heights())
        bars.aimAt(floatArrayOf(0.2f, 0.4f, 1f))
        assertTrue(bars.moveTo(0.5f))
        assertEquals(0.1f, bars[0], 1e-6f)
        assertEquals(0.5f, bars[2], 1e-6f)
        assertTrue(bars.moveTo(1f))
        assertEquals(0.4f, bars[1], 1e-6f)
        assertEquals(1f, bars[2], 1e-6f)
    }

    @Test
    fun aNewTargetStartsFromWhatIsDrawn() {
        val bars = BarMotion(1)
        bars.aimAt(floatArrayOf(1f))
        bars.moveTo(0.25f)
        bars.aimAt(floatArrayOf(0f))
        // 刚换目标的那一帧进度是 0：柱子不动，也就不用重画
        assertFalse(bars.moveTo(0f))
        assertEquals(0.25f, bars[0], 1e-6f)
        assertTrue(bars.moveTo(0.5f))
        assertEquals(0.125f, bars[0], 1e-6f)
    }

    @Test
    fun barsAlreadyThereDoNotMove() {
        val bars = BarMotion(2)
        bars.aimAt(null)
        for (progress in listOf(0f, 0.3f, 1f)) assertFalse(bars.moveTo(progress))
        bars.aimAt(floatArrayOf(0.5f, 0.5f))
        bars.moveTo(1f)
        bars.aimAt(floatArrayOf(0.5f, 0.5f))
        for (progress in listOf(0f, 0.3f, 1f)) assertFalse(bars.moveTo(progress))
    }

    @Test
    fun noSpectrumAndMissingBarsFallToZero() {
        val bars = BarMotion(3)
        bars.aimAt(floatArrayOf(1f, 1f, 1f))
        bars.moveTo(1f)
        bars.aimAt(floatArrayOf(1f))
        bars.moveTo(1f)
        assertEquals(listOf(1f, 0f, 0f), bars.heights())
        bars.aimAt(null)
        bars.moveTo(1f)
        assertEquals(listOf(0f, 0f, 0f), bars.heights())
    }

    /** 目标和进度随便来：每一步画的都是「起点 + (目标 − 起点) × 进度」，换目标时的起点是上一步画的。 */
    @Test
    fun everyStepIsAStraightMixOfWhereItWasAndWhereItGoes() {
        val random = Random(7)
        val bars = BarMotion(5)
        var from = FloatArray(5)
        var to = FloatArray(5)
        var progress = 1f
        repeat(500) {
            if (random.nextInt(3) == 0) {
                from = FloatArray(5) { from[it] + (to[it] - from[it]) * progress }
                to = FloatArray(5) { random.nextFloat() }
                bars.aimAt(to)
                progress = 0f
            } else {
                progress = random.nextFloat()
            }
            val before = bars.heights()
            val moved = bars.moveTo(progress)
            for (i in 0 until 5) assertEquals(from[i] + (to[i] - from[i]) * progress, bars[i], 1e-6f)
            assertEquals(before != bars.heights(), moved)
        }
    }

    @Test
    fun levelBarFollowsFromWhereItIs() {
        val level = LevelMotion(SoundMath.LEVEL_BAR_LOW_DB)
        assertEquals(0, level.lit)
        level.aimAt(SoundMath.LEVEL_BAR_HIGH_DB)
        assertEquals(0, level.moveTo(0f))
        assertEquals(SoundMath.LEVEL_SEGMENTS / 2, level.moveTo(0.5f))
        // 半路上没有信号了：从一半往回落，落到底全灭
        level.aimAt(SoundMath.LEVEL_BAR_LOW_DB)
        assertEquals(SoundMath.LEVEL_SEGMENTS / 2, level.moveTo(0f))
        assertEquals(SoundMath.LEVEL_SEGMENTS / 4, level.moveTo(0.5f))
        assertEquals(0, level.moveTo(1f))
    }
}
