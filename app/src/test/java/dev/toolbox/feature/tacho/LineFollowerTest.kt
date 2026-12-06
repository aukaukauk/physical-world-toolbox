package dev.toolbox.feature.tacho

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineFollowerTest {

    private fun line(hz: Double, score: Double) =
        SpectralLine(hz, prominenceDb = score, harmonics = 0, score = score, nearMains = false)

    @Test
    fun `auto keeps the current line until another is clearly higher`() {
        val f = LineFollower()
        assertEquals(105.0, f.pick(listOf(line(105.0, 21.0), line(160.0, 20.0)))!!.frequencyHz, 0.0)
        // 分数差 1 dB 来回变：不换
        assertEquals(105.0, f.pick(listOf(line(105.0, 20.0), line(160.0, 21.0)))!!.frequencyHz, 0.0)
        assertEquals(105.0, f.pick(listOf(line(105.0, 21.0), line(160.0, 20.0)))!!.frequencyHz, 0.0)
        assertEquals(105.0, f.pick(listOf(line(105.0, 20.0), line(160.0, 21.0)))!!.frequencyHz, 0.0)
        // 差到 4 dB：换
        assertEquals(160.0, f.pick(listOf(line(105.0, 20.0), line(160.0, 24.0)))!!.frequencyHz, 0.0)
        assertFalse(f.manual)
    }

    @Test
    fun `auto with no lines gives nothing`() {
        val f = LineFollower()
        assertNull(f.pick(emptyList()))
    }

    @Test
    fun `manual lock follows a slowly drifting line`() {
        val f = LineFollower()
        f.select(105.0)
        assertTrue(f.manual)
        // 107 离 105 不到 3 %，109 离 107 也不到；一直跟着，虽然别的线分数更高
        assertEquals(107.0, f.pick(listOf(line(107.0, 12.0), line(300.0, 30.0)))!!.frequencyHz, 0.0)
        assertEquals(109.0, f.pick(listOf(line(109.0, 12.0), line(300.0, 30.0)))!!.frequencyHz, 0.0)
        assertEquals(109.0, f.lockedHz!!, 0.0)
    }

    @Test
    fun `manual lock is lost after fifteen misses but not released`() {
        val f = LineFollower()
        f.select(105.0)
        f.pick(listOf(line(105.0, 12.0)))
        repeat(LineFollower.LOST_UPDATES - 1) {
            // 一时找不到：仍给上一次找到的那条
            assertEquals(105.0, f.pick(listOf(line(300.0, 30.0)))!!.frequencyHz, 0.0)
            assertFalse(f.lost)
        }
        assertNull(f.pick(listOf(line(300.0, 30.0))))
        assertTrue(f.lost)
        assertTrue(f.manual)
        // 回来了就接着跟
        assertEquals(106.0, f.pick(listOf(line(106.0, 12.0)))!!.frequencyHz, 0.0)
        assertFalse(f.lost)
    }

    @Test
    fun `an interruption forgets the last match but keeps the lock`() {
        val f = LineFollower()
        f.select(105.0)
        f.pick(listOf(line(105.0, 12.0)))
        f.interrupt()
        assertNull(f.pick(listOf(line(300.0, 30.0))))
        assertTrue(f.manual)
        assertFalse(f.lost)
        assertEquals(105.5, f.pick(listOf(line(105.5, 12.0)))!!.frequencyHz, 0.0)
    }

    @Test
    fun `selecting null returns to auto`() {
        val f = LineFollower()
        f.select(105.0)
        f.select(null)
        assertFalse(f.manual)
        assertEquals(300.0, f.pick(listOf(line(105.0, 12.0), line(300.0, 30.0)))!!.frequencyHz, 0.0)
    }

    @Test
    fun `a line more than three percent away is not the same line`() {
        val f = LineFollower()
        f.select(100.0)
        assertNull(f.pick(listOf(line(103.5, 20.0))))
        assertEquals(102.9, f.pick(listOf(line(102.9, 20.0)))!!.frequencyHz, 0.0)
    }
}
