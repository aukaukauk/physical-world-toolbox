package dev.toolbox.feature.scope

import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScopeStateReducerTest {

    private val running = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "未处理")
    private val trace = ScopeTrace(FloatArray(4) { -0.1f }, FloatArray(4) { 0.1f })
    private val readings = ScopeMeasurements(peakToPeak = 0.2f, rmsDbfs = -20f, frequencyHz = 440.0, triggered = true)
    private val frame = ScopeFrame(trace, true, 0.1f, Timebase.MS_5, readings, false)

    @Test
    fun `a fresh frame is shown`() {
        val s = ScopeStateReducer().reduce(frame, running, Timebase.MS_5, null)
        assertSame(trace, s.trace)
        assertTrue(s.triggered)
        assertEquals(0.1f, s.scale, 0f)
        assertSame(readings, s.measurements)
        assertTrue(s.canFreeze)
        assertFalse(s.frozen)
    }

    @Test
    fun `failure hides the last frame and recovery waits for a new one`() {
        val r = ScopeStateReducer()
        r.reduce(frame, running, Timebase.MS_5, null)
        val failed = r.reduce(frame, MicStatus.Failed(MicFailure.OPEN_FAILED), Timebase.MS_5, null)
        assertEquals(MicFailure.OPEN_FAILED, failed.failure)
        assertNull(failed.trace)
        assertNull(failed.measurements)
        assertFalse(failed.canFreeze)
        // 重试后新的一帧来之前，手里还是出错前那一帧：不显示
        val retried = r.reduce(frame, MicStatus.Opening, Timebase.MS_5, null)
        assertNull(retried.trace)
        assertNull(retried.failure)
        val fresh = frame.copy(scale = 0.2f)
        assertEquals(0.2f, r.reduce(fresh, running, Timebase.MS_5, null).scale, 0f)
    }

    @Test
    fun `a frame from the previous timebase is not drawn but its readings stay`() {
        val s = ScopeStateReducer().reduce(frame, running, Timebase.MS_20, null)
        assertEquals(Timebase.MS_20, s.timebase)
        assertNull(s.trace)
        assertFalse(s.triggered)
        assertSame(readings, s.measurements)
    }

    @Test
    fun `frozen frame wins over the microphone status`() {
        val frozen = ScopeFreeze(ScopeCapture(FloatArray(10), 48_000), frame.copy(timebase = Timebase.MS_1))
        val s = ScopeStateReducer().reduce(null, MicStatus.Failed(MicFailure.STREAM_ERROR), Timebase.MS_1, frozen)
        assertTrue(s.frozen)
        assertTrue(s.canFreeze)
        assertNull(s.failure)
        assertSame(trace, s.trace)
        assertEquals(Timebase.MS_1, s.timebase)
    }

    @Test
    fun `no signal is passed through`() {
        val silent = ScopeFrame(null, false, 0.1f, Timebase.MS_5, null, true)
        val s = ScopeStateReducer().reduce(silent, running, Timebase.MS_5, null)
        assertTrue(s.noSignal)
        assertNull(s.trace)
        assertFalse(s.canFreeze)
    }
}
