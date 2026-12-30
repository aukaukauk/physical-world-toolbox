package dev.toolbox.feature.noiserng

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RowLockTest {
    private val rows = 0 until ResultDots.SIDE
    private val end = RowLock.MILLIS.toFloat()

    @Test
    fun `rows lock from top to bottom and stay locked`() {
        for (row in rows) {
            assertEquals(0f, RowLock.locked(row, 0f), 0f)
            var before = 0f
            for (ms in 0..RowLock.MILLIS) {
                val now = RowLock.locked(row, ms.toFloat())
                assertTrue(now >= before)
                if (row > 0) assertTrue(RowLock.locked(row - 1, ms.toFloat()) >= now)
                before = now
            }
            assertEquals(1f, before, 0f)
        }
        assertEquals(1f, RowLock.size(1f), 1e-3f)
    }

    @Test
    fun `everything is in place when the animation ends`() {
        for (row in rows) {
            for (col in rows) assertEquals(1f, RowLock.shown(col, row, end), 0f)
            assertEquals(1f, RowLock.cleared(row, end), 0f)
        }
        assertEquals(1f, RowLock.written(end), 0f)
    }

    @Test
    fun `a row only turns into the result after it has locked`() {
        for (ms in 0..RowLock.MILLIS) for (row in rows) {
            if (RowLock.locked(row, ms.toFloat()) == 1f) continue
            // 最下面两行刚停住就轮到它翻，可以挨着，不能抢先一大截
            for (col in rows) assertTrue(RowLock.shown(col, row, ms.toFloat()) < 0.05f)
        }
    }

    @Test
    fun `sources stop from top to bottom`() {
        for (lane in 0 until NoiseFlow.LANES) {
            assertTrue(RowLock.pouring(lane, 0f))
            assertFalse(RowLock.pouring(lane, end))
        }
        assertTrue((0..RowLock.MILLIS).none { !RowLock.pouring(NoiseFlow.SYSTEM, it.toFloat()) && RowLock.pouring(0, it.toFloat()) })
    }

    @Test
    fun `noise cells only take real bits and change a few at a time`() {
        val random = Random(8)
        val ones = NoiseTraces(NoiseSource.entries.map { s -> BooleanArray(24) { s.counts } })
        val grid = NoiseGrid()
        grid.advance(1f, NoiseTraces.EMPTY)
        assertFalse(grid.filled)
        // 有计入熵的源时不用别的源
        grid.fill(ones)
        assertTrue((0 until ToeplitzHash.OUT_BITS).all { grid.now(it) == true && grid.next(it) == true })

        val mixed = NoiseTraces(NoiseSource.entries.map { BooleanArray(24) { random.nextBoolean() } })
        repeat(240) {
            val before = (0 until ToeplitzHash.OUT_BITS).map { k -> grid.next(k) to grid.change(k) }
            grid.advance(1 / 60f, mixed)
            var swapped = 0
            for (k in before.indices) {
                val (next, change) = before[k]
                if (grid.change(k) >= change) continue
                // 换位只在上一次换完以后
                assertEquals(1f, change, 0f)
                assertEquals(next, grid.now(k))
                swapped++
            }
            assertTrue(abs(swapped - ToeplitzHash.OUT_BITS * 11 / 60) < 12)
        }
    }
}
