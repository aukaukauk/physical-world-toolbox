package dev.toolbox.feature.steps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepTrackerTest {

    private val s = 1_000_000_000L
    private val t0 = 5_000 * s

    @Test
    fun `steps count from the first counter reading, not from boot`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        assertFalse(tracker.snapshot(t0).hasReading)
        tracker.onCounter(48_210f, t0 + s)
        val first = tracker.snapshot(t0 + s)
        assertTrue(first.hasReading)
        assertEquals(0, first.steps)
        tracker.onCounter(48_215f, t0 + 4 * s)
        tracker.onCounter(48_232f, t0 + 12 * s)
        val later = tracker.snapshot(t0 + 12 * s)
        assertEquals(22, later.steps)
        assertEquals(12 * s, later.elapsedNanos)
    }

    @Test
    fun `counter going backwards takes a new baseline instead of counting negative`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        tracker.onCounter(1_000f, t0)
        tracker.onCounter(1_010f, t0 + s)
        tracker.onCounter(3f, t0 + 2 * s)
        tracker.onCounter(8f, t0 + 3 * s)
        assertEquals(15, tracker.snapshot(t0 + 3 * s).steps)
    }

    @Test
    fun `reset starts over from the current counter value`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        tracker.onCounter(500f, t0)
        tracker.onCounter(560f, t0 + 30 * s)
        tracker.reset(t0 + 31 * s)
        val afterReset = tracker.snapshot(t0 + 31 * s)
        assertEquals(0, afterReset.steps)
        assertEquals(0L, afterReset.elapsedNanos)
        assertTrue(afterReset.minuteBars.dropLast(1).all { it == null })
        tracker.onCounter(565f, t0 + 40 * s)
        assertEquals(5, tracker.snapshot(t0 + 40 * s).steps)
    }

    @Test
    fun `a recorded walk counts from its own start and freezes when stopped`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        tracker.onCounter(100f, t0)
        tracker.onCounter(130f, t0 + 20 * s)
        tracker.startWalk(t0 + 20 * s)
        tracker.onCounter(190f, t0 + 50 * s)
        val walking = tracker.snapshot(t0 + 50 * s)
        assertEquals(StepMode.WALKING, walking.mode)
        assertEquals(60, walking.steps)
        assertEquals(30 * s, walking.elapsedNanos)
        tracker.onCounter(250f, t0 + 80 * s)
        tracker.stopWalk(t0 + 80 * s)
        tracker.onCounter(400f, t0 + 200 * s)
        val done = tracker.snapshot(t0 + 200 * s)
        assertEquals(StepMode.DONE, done.mode)
        assertEquals(120, done.steps)
        assertEquals(60 * s, done.elapsedNanos)
        // 整段平均：120 步 / 1 分钟
        assertEquals(120f, done.cadence!!, 1e-3f)
        // 停在结果上时，打开以来的总数照样在走
        tracker.reset(t0 + 201 * s)
        assertEquals(StepMode.FREE, tracker.snapshot(t0 + 201 * s).mode)
    }

    @Test
    fun `cadence from counter increments over the last twenty seconds`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        tracker.onCounter(0f, t0)
        assertNull(tracker.snapshot(t0 + 2 * s).cadence)
        // 每秒 2 步，计步器每 2 秒报一次
        for (i in 1..20) tracker.onCounter(4f * i, t0 + 2 * i * s)
        val c = tracker.snapshot(t0 + 40 * s).cadence!!
        assertEquals(120f, c, 1e-3f)
        // 停下 30 秒后步频归零
        assertEquals(0f, tracker.snapshot(t0 + 70 * s).cadence!!, 1e-3f)
    }

    @Test
    fun `cadence prefers the step detector`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        tracker.onCounter(10f, t0)
        // 步伐检测每 0.5 秒一步；计步器一直没更新（批量上报的延迟）
        for (i in 1..40) tracker.onDetector(t0 + i * s / 2)
        assertEquals(120f, tracker.snapshot(t0 + 20 * s).cadence!!, 1e-3f)
    }

    @Test
    fun `steps taken while away are added on return but kept out of the cadence`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        tracker.onCounter(1_000f, t0)
        tracker.onCounter(1_020f, t0 + 10 * s)
        // 退到后台 5 分钟，回来时计步器报新的总数
        tracker.activate(t0 + 310 * s)
        tracker.onCounter(1_620f, t0 + 310 * s)
        val back = tracker.snapshot(t0 + 330 * s)
        assertEquals(620, back.steps)
        assertEquals(0f, back.cadence!!, 1e-3f)
        // 补上的 600 步记在回来的那一分钟
        assertEquals(600, back.minuteBars.last())
    }

    @Test
    fun `minute bars hold the last twenty four minutes, older minutes before opening are empty`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        tracker.onCounter(0f, t0)
        tracker.onCounter(90f, t0 + 50 * s)
        tracker.onCounter(200f, t0 + 70 * s)
        val bars = tracker.snapshot(t0 + 70 * s).minuteBars
        assertEquals(StepTracker.MINUTE_BARS, bars.size)
        assertEquals(listOf(90, 110), bars.takeLast(2))
        assertTrue(bars.dropLast(2).all { it == null })
        // 30 分钟后，最早的几分钟滚出去
        val later = tracker.snapshot(t0 + 30 * 60 * s).minuteBars
        assertTrue(later.all { it == 0 })
    }

    @Test
    fun `detector time excludes replay, counts late steps and ignores duplicate reports`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        tracker.onCounter(0f, t0)
        tracker.onDetector(t0 - s)
        tracker.onCounter(3f, t0 + 3 * s)
        // 旧检测事件也不能压过累计计步器给出的步频。
        assertEquals(36f, tracker.snapshot(t0 + 5 * s).cadence!!, 0f)
        tracker.onDetector(t0 + 4 * s)
        tracker.onDetector(t0 + s)
        tracker.onDetector(t0 + s)
        tracker.onDetector(t0 + 8 * s)
        assertEquals(24f, tracker.snapshot(t0 + 5 * s).cadence!!, 0f)
        assertEquals(3f, tracker.snapshot(t0 + 24 * s).cadence!!, 0f)
        tracker.reset(t0 + 40 * s)
        tracker.onDetector(t0 + 39 * s)
        assertEquals(0f, tracker.snapshot(t0 + 45 * s).cadence!!, 0f)
    }

    @Test
    fun `minute slots wrap, preserve snapshots and clear on reset`() {
        val tracker = StepTracker()
        tracker.activate(t0)
        tracker.onCounter(1000f, t0)
        tracker.onCounter(1012f, t0 + s)
        val old = tracker.snapshot(t0 + 5 * s)
        val later = t0 + 48 * StepTracker.MINUTE_NANOS
        tracker.onCounter(1020f, later)
        val current = tracker.snapshot(later)
        assertEquals(12, old.minuteBars.last())
        assertEquals(8, current.minuteBars.last())
        assertTrue(current.minuteBars.dropLast(1).all { it == 0 })
        tracker.reset(later)
        assertEquals(0, tracker.snapshot(later).minuteBars.last())
        assertEquals(8, current.minuteBars.last())
    }

    @Test
    fun `formatting`() {
        assertEquals("6,482", StepTracker.formatSteps(6482))
        assertEquals("0", StepTracker.formatSteps(0))
        assertEquals("0.70", StepTracker.formatStride(70))
        assertEquals("1.05", StepTracker.formatStride(105))
        assertEquals("4:05", StepTracker.formatDuration(245 * s))
        assertEquals("1:02:03", StepTracker.formatDuration(3723 * s))
        assertEquals(140.0, StepTracker.distanceMeters(200, 70), 1e-9)
    }
}
