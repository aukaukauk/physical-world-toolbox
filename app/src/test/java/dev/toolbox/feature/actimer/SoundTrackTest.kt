package dev.toolbox.feature.actimer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundTrackTest {
    private val last = SoundTrackRecorder.BARS - 1

    @Test
    fun `four frames make one bar and the loudest one counts`() {
        val r = SoundTrackRecorder()
        r.add(0.02, 5f, timing = false)
        r.add(0.02, 30f, timing = true)
        r.add(0.02, null, timing = false)
        val full = r.add(0.02, 8f, timing = false)
        assertEquals(30f, full.levels[last], 0f)
        assertTrue(full.timed[last])
        assertEquals(1f, full.filled, 1e-4f)
        assertTrue(full.levels[last - 1].isNaN())
        val next = r.add(0.02, 6f, timing = false)
        assertEquals(30f, next.levels[last - 1], 0f)
        assertEquals(6f, next.levels[last], 0f)
        assertFalse(next.timed[last])
        assertEquals(0.25f, next.filled, 1e-4f)
        // 交出去的那份不再变
        assertEquals(30f, full.levels[last], 0f)
    }

    @Test
    fun `bars stay the same length over a long run`() {
        val r = SoundTrackRecorder()
        repeat(100_000) { i ->
            val filled = r.add(0.02, 1f, timing = false).filled
            assertEquals((i % 4 + 1) / 4f, filled, 1e-3f)
        }
    }

    @Test
    fun `frames that do not divide evenly still fill the bars`() {
        val r = SoundTrackRecorder()
        var bars = 0
        repeat(1_000) { if (r.add(0.03, 1f, timing = false).filled < 0.4f) bars++ }
        assertTrue(bars in 300..400)
    }
}
