package dev.toolbox.feature.voice

import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.feature.pitch.PitchEstimate
import dev.toolbox.feature.pitch.PitchFrame
import dev.toolbox.feature.pitch.PitchFrameStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTrackerTest {
    private fun voiced(hz: Double) = PitchFrame(PitchFrameStatus.PITCHED, PitchEstimate(hz, 0.95f), 0.95f, 0.02)
    private val quiet = PitchFrame(PitchFrameStatus.QUIET, null, null, 0.02)

    @Test
    fun `axis is logarithmic and clamps`() {
        assertEquals(0f, VoiceMath.axisFraction(40.0), 0f)
        assertEquals(1f, VoiceMath.axisFraction(500.0), 0f)
        // 对数刻度：低端到 2 倍频和 2 倍频到 4 倍频一样宽
        val a = VoiceMath.axisFraction(74.0)
        val b = VoiceMath.axisFraction(148.0)
        val c = VoiceMath.axisFraction(296.0)
        assertEquals(b - a, c - b, 1e-5f)
    }

    @Test
    fun `percentile interpolates`() {
        val sorted = doubleArrayOf(100.0, 110.0, 120.0, 130.0, 140.0)
        assertEquals(120.0, VoiceMath.percentile(sorted, 0.5), 1e-9)
        assertEquals(104.0, VoiceMath.percentile(sorted, 0.1), 1e-9)
        assertEquals(140.0, VoiceMath.percentile(sorted, 1.0), 1e-9)
        assertEquals(110.0, VoiceMath.percentile(sorted, 0.5, size = 3), 1e-9)
    }

    @Test
    fun `formats`() {
        assertEquals("172", VoiceMath.formatHz(171.6))
        assertEquals("148–198", VoiceMath.formatRange(148.2, 197.6))
    }

    @Test
    fun `trace scrolls and breaks on silence`() {
        val tracker = VoiceTracker()
        tracker.update(voiced(150.0))
        tracker.update(quiet)
        val out = tracker.update(voiced(150.0)).trace.values
        assertEquals(VoiceTracker.TRACE_POINTS, out.size)
        assertEquals(150f, out[out.size - 1], 0.01f)
        assertTrue(out[out.size - 2].isNaN())
        assertEquals(150f, out[out.size - 3], 0.01f)
        assertTrue(out[0].isNaN())
    }

    @Test
    fun `out of range estimates are ignored`() {
        val tracker = VoiceTracker()
        val out = tracker.update(voiced(900.0))
        assertTrue(out.trace.values.last().isNaN())
        assertNull(out.currentHz)
    }

    @Test
    fun `a single octave error does not reach the trace`() {
        val tracker = VoiceTracker()
        repeat(5) { tracker.update(voiced(140.0)) }
        val jump = tracker.update(voiced(280.0))
        assertEquals(140f, jump.trace.values.last(), 0.01f)
    }

    @Test
    fun `stats need half a second of voice`() {
        val tracker = VoiceTracker()
        repeat(24) { assertNull(tracker.update(voiced(150.0)).stats) }
        assertNotNull(tracker.update(voiced(150.0)).stats)
    }

    @Test
    fun `stats give median and the middle eighty percent`() {
        val tracker = VoiceTracker()
        // 100 到 199 Hz 各一帧，中间夹着停顿（停顿不算）
        var last: VoiceSnapshot? = null
        for (hz in 100 until 200) {
            tracker.update(quiet)
            tracker.update(quiet)
            tracker.update(quiet)
            tracker.update(quiet)
            tracker.update(quiet)
            tracker.update(quiet)
            last = tracker.update(voiced(hz.toDouble()))
        }
        val stats = last!!.stats!!
        assertEquals(149.5, stats.medianHz, 1e-9)
        assertEquals(109.9, stats.lowHz, 1e-9)
        assertEquals(189.1, stats.highHz, 1e-9)
        assertEquals(2.0, stats.voicedSeconds, 1e-9)
    }

    @Test
    fun `current reading holds briefly then clears`() {
        val tracker = VoiceTracker()
        repeat(30) { tracker.update(voiced(200.0)) }
        assertEquals(200.0, tracker.update(quiet).currentHz!!, 0.01)
        var out = tracker.update(quiet)
        repeat(20) { out = tracker.update(quiet) }
        assertNull(out.currentHz)
        // 统计留着
        assertNotNull(out.stats)
    }

    @Test
    fun `clear empties everything`() {
        val tracker = VoiceTracker()
        repeat(40) { tracker.update(voiced(200.0)) }
        tracker.clear()
        val out = tracker.snapshot()
        assertTrue(out.trace.values.all { it.isNaN() })
        assertNull(out.currentHz)
        assertNull(out.stats)
    }

    @Test
    fun `reducer hides readings on failure and while paused`() {
        val tracker = VoiceTracker()
        repeat(40) { tracker.update(voiced(200.0)) }
        val snapshot = tracker.snapshot()
        val reducer = VoiceStateReducer()
        val failed = reducer.reduce(snapshot, MicStatus.Failed(MicFailure.STREAM_ERROR), paused = false)
        assertEquals(MicFailure.STREAM_ERROR, failed.failure)
        assertNull(failed.stats)
        val paused = reducer.reduce(snapshot, MicStatus.Idle, paused = true)
        assertNull(paused.currentHz)
        assertNotNull(paused.stats)
        assertTrue(paused.hasData)
        assertFalse(VoiceUiState().hasData)
    }
}
