package dev.toolbox.feature.torch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TorchLevelsTest {

    private fun levels(maxLevel: Int) = (1..TorchLevels.segmentCount(maxLevel)).map { TorchLevels.levelOf(it, maxLevel) }

    @Test
    fun hundredLevelsSplitIntoFiveEvenSegments() {
        // 小米等机型报 100 档
        assertEquals(listOf(20, 40, 60, 80, 100), levels(100))
    }

    @Test
    fun fiveLevelsAreOneSegmentEach() {
        assertEquals(listOf(1, 2, 3, 4, 5), levels(5))
    }

    @Test
    fun fewerThanFiveLevelsUseThemAll() {
        assertEquals(listOf(1, 2, 3), levels(3))
        assertEquals(listOf(1, 2), levels(2))
    }

    @Test
    fun onOffOnlyHasASingleSegment() {
        assertEquals(1, TorchLevels.segmentCount(1))
        assertEquals(listOf(1), levels(1))
        // 系统报的异常值（0 档）按只能开关处理
        assertEquals(1, TorchLevels.segmentCount(0))
        assertEquals(1, TorchLevels.levelOf(1, 0))
    }

    @Test
    fun unevenCountsStillEndAtMaxAndNeverRepeat() {
        assertEquals(listOf(2, 3, 4, 5, 6), levels(6))
        assertEquals(listOf(2, 3, 5, 6, 7), levels(7))
        for (max in 1..300) {
            val l = levels(max)
            assertEquals("最高一段是最大档：$max", max, l.last())
            assertTrue("逐段变亮、不重复：$max $l", l.zipWithNext().all { (a, b) -> b > a })
            // 最低一段不暗于最大档的五分之一（不到 5 档时就是最低档 1）
            assertTrue("最低一段不要太暗：$max $l", l.first() * TorchLevels.MAX_SEGMENTS >= max)
            assertTrue(l.first() >= 1)
        }
    }

    @Test
    fun outOfRangeSegmentsClampToTheEnds() {
        assertEquals(20, TorchLevels.levelOf(0, 100))
        assertEquals(100, TorchLevels.levelOf(9, 100))
        assertEquals(3, TorchLevels.levelOf(5, 3))
    }

    @Test
    fun startingSegmentFollowsTheSystemDefault() {
        assertEquals(5, TorchLevels.segmentFor(100, 100))
        assertEquals(1, TorchLevels.segmentFor(1, 100))
        assertEquals(2, TorchLevels.segmentFor(37, 100))
        // 50 离 40、60 一样近：取亮的
        assertEquals(3, TorchLevels.segmentFor(50, 100))
        assertEquals(3, TorchLevels.segmentFor(3, 5))
        assertEquals(1, TorchLevels.segmentFor(1, 1))
        for (max in 1..120) for (default in 1..max) {
            val s = TorchLevels.segmentFor(default, max)
            assertTrue(s in 1..TorchLevels.segmentCount(max))
        }
    }
}
