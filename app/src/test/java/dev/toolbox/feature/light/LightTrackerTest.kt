package dev.toolbox.feature.light

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LightTrackerTest {

    private val tracker = LightTracker()
    private val ms = 1_000_000L

    @Test
    fun `switching starts the statistics over with the first reading of the other side`() {
        tracker.accept(LightSide.FRONT, 100f, 0)
        tracker.accept(LightSide.FRONT, 300f, 10 * ms)
        tracker.select(LightSide.BACK, 20 * ms)
        // 新读数还没来：先留着旧的，免得闪一下
        assertEquals(100f, tracker.min(30 * ms))
        assertEquals(300f, tracker.max(30 * ms))
        assertTrue(tracker.accept(LightSide.BACK, 50f, 40 * ms))
        assertEquals(50f, tracker.min(50 * ms))
        assertEquals(50f, tracker.max(50 * ms))
        assertEquals(50f, tracker.average(50 * ms))
    }

    @Test
    fun `a late reading from the side just left is dropped`() {
        tracker.accept(LightSide.FRONT, 100f, 0)
        tracker.select(LightSide.BACK, 10 * ms)
        assertFalse(tracker.accept(LightSide.FRONT, 900f, 11 * ms))
        assertNull(tracker.latestLux)
        tracker.accept(LightSide.BACK, 50f, 12 * ms)
        assertEquals(50f, tracker.max(13 * ms))
    }

    @Test
    fun `a side that never reports goes silent and hides the old numbers`() {
        tracker.accept(LightSide.FRONT, 100f, 0)
        tracker.select(LightSide.BACK, 0)
        assertFalse(tracker.silent(LightTracker.HOLD_NANOS))
        val late = LightTracker.HOLD_NANOS + 1
        assertTrue(tracker.silent(late))
        assertNull(tracker.min(late))
        assertNull(tracker.average(late))
        assertNull(tracker.max(late))
        // 终于来了一条，照常
        tracker.accept(LightSide.BACK, 7f, late)
        assertFalse(tracker.silent(late * 10))
        assertEquals(7f, tracker.min(late))
    }

    @Test
    fun `without new readings the numbers next change when the average moves on or the old side goes silent`() {
        val text = LightMath::formatLux
        assertNull(tracker.nanosToNextChange(0, text))
        tracker.accept(LightSide.FRONT, 100f, 0)
        assertNull(tracker.nanosToNextChange(500 * ms, text))
        tracker.accept(LightSide.FRONT, 300f, 10_000 * ms)
        val average = tracker.nanosToNextChange(10_000 * ms, text)!!
        assertEquals("100", text(tracker.average(10_000 * ms)!!))
        assertEquals("101", text(tracker.average(10_000 * ms + average)!!))
        // 换到另一面、传感器停下：平均停着，等的是旧数字什么时候收掉
        tracker.select(LightSide.BACK, 20_000 * ms)
        tracker.pause(20_000 * ms)
        val silence = tracker.nanosToNextChange(20_100 * ms, text)!!
        assertFalse(tracker.silent(20_100 * ms + silence - 1))
        assertTrue(tracker.silent(20_100 * ms + silence))
        // 收掉以后没有东西会自己变
        assertNull(tracker.nanosToNextChange(21_000 * ms, text))
    }

    @Test
    fun `leaving the page and coming back on the same side keeps the statistics`() {
        tracker.accept(LightSide.FRONT, 100f, 0)
        tracker.pause(10 * ms)
        assertNull(tracker.latestLux)
        tracker.select(LightSide.FRONT, 15 * ms)
        assertFalse(tracker.silent(LightTracker.HOLD_NANOS * 10))
        tracker.accept(LightSide.FRONT, 200f, 20 * ms)
        assertEquals(100f, tracker.min(20 * ms))
        assertEquals(200f, tracker.max(20 * ms))
    }
}
