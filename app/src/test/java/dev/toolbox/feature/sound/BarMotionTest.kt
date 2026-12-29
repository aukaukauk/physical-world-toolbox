package dev.toolbox.feature.sound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 电平条和频谱柱走到哪了：每一拍靠近目标几成，没动就说没动。 */
class BarMotionTest {

    private fun BarMotion.heights() = List(size) { this[it] }

    @Test
    fun barsStartAtZeroAndCloseInOnTheTarget() {
        val bars = BarMotion(3)
        assertEquals(listOf(0f, 0f, 0f), bars.heights())
        val target = floatArrayOf(0.2f, 0.4f, 1f)
        // 给 0 只问要不要动，不真的动
        assertTrue(bars.approach(target, 0f))
        assertEquals(0, bars.moves)
        assertTrue(bars.approach(target, 0.5f))
        assertEquals(1, bars.moves)
        assertEquals(0.1f, bars[0], 1e-6f)
        assertEquals(0.5f, bars[2], 1e-6f)
        assertTrue(bars.approach(target, 0.5f))
        assertEquals(0.75f, bars[2], 1e-6f)
        assertFalse(bars.approach(target, 1f))
        assertEquals(target.toList(), bars.heights())
    }

    @Test
    fun aNewTargetStartsFromWhatIsDrawn() {
        val bars = BarMotion(1)
        bars.approach(floatArrayOf(1f), 0.25f)
        // 换了目标，从画着的样子往回走
        assertTrue(bars.approach(floatArrayOf(0f), 0.5f))
        assertEquals(0.125f, bars[0], 1e-6f)
    }

    @Test
    fun barsAlreadyThereDoNotMove() {
        val bars = BarMotion(2)
        for (share in listOf(0f, 0.3f, 1f)) assertFalse(bars.approach(null, share))
        assertEquals(0, bars.moves)
        bars.approach(floatArrayOf(0.5f, 0.5f), 1f)
        assertEquals(1, bars.moves)
        for (share in listOf(0f, 0.3f, 1f)) assertFalse(bars.approach(floatArrayOf(0.5f, 0.5f), share))
        assertEquals(1, bars.moves)
    }

    @Test
    fun noSpectrumAndMissingBarsFallToZero() {
        val bars = BarMotion(3)
        bars.approach(floatArrayOf(1f, 1f, 1f), 1f)
        bars.approach(floatArrayOf(1f), 1f)
        assertEquals(listOf(1f, 0f, 0f), bars.heights())
        bars.approach(null, 1f)
        assertEquals(listOf(0f, 0f, 0f), bars.heights())
    }

    /** 目标不变时一定走得到，走到了就停在目标上，不留一点点差。 */
    @Test
    fun barsArriveAndStop() {
        val random = Random(7)
        val bars = BarMotion(5)
        repeat(100) {
            val target = FloatArray(5) { random.nextFloat() }
            val before = bars.heights()
            var steps = 0
            while (bars.approach(target, 0.17f)) {
                assertTrue(++steps < 100)
                // 一路朝着目标，不越过去
                for (i in 0 until 5) assertTrue(bars[i] in minOf(before[i], target[i])..maxOf(before[i], target[i]))
            }
            assertEquals(target.toList(), bars.heights())
        }
    }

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
