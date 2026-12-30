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
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class ScopeStateReducerTest {

    private val running = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "未处理")
    private val trace = ScopeTrace(FloatArray(4) { -0.1f }, FloatArray(4) { 0.1f })
    private val readings = ScopeMeasurements(peakToPeak = 0.2f, rmsDbfs = -20f, triggered = true)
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

    /** 冻结以后点「继续」：[last] 是冻结前收到的最后一帧，这时手里还是它。 */
    private fun resumed(last: ScopeFrame? = frame.copy(scale = 0.5f)): ScopeStateReducer {
        val r = ScopeStateReducer()
        r.reduce(last, running, Timebase.MS_5, ScopeFreeze(ScopeCapture(FloatArray(10), 48_000), frame))
        return r
    }

    @Test
    fun `after resuming the frozen frame stays until a new waveform comes`() {
        val last = frame.copy(scale = 0.5f)
        val r = resumed(last)
        val filling = ScopeFrame(null, false, 0.05f, Timebase.MS_5, null, false)
        for (f in listOf(last, null, filling)) {
            val s = r.reduce(f, MicStatus.Opening, Timebase.MS_5, null)
            assertSame(trace, s.trace)
            assertEquals(0.1f, s.scale, 0f)
            assertSame(readings, s.measurements)
            assertTrue(s.canFreeze)
            assertFalse(s.frozen)
        }
        // 新的波形先来，读数要再多攒几帧
        val next = ScopeTrace(FloatArray(4) { -0.2f }, FloatArray(4) { 0.2f })
        val drawn = r.reduce(ScopeFrame(next, true, 0.2f, Timebase.MS_5, null, false), running, Timebase.MS_5, null)
        assertSame(next, drawn.trace)
        assertEquals(0.2f, drawn.scale, 0f)
        assertSame(readings, drawn.measurements)
        val measured = readings.copy(rmsDbfs = -12f)
        val s = r.reduce(ScopeFrame(next, true, 0.2f, Timebase.MS_5, measured, false), running, Timebase.MS_5, null)
        assertSame(measured, s.measurements)
        // 接上以后冻结的那一帧就不再出现
        assertNull(r.reduce(null, running, Timebase.MS_5, null).trace)
    }

    @Test
    fun `once a new waveform came the frozen one never shows again`() {
        val r = resumed()
        val next = ScopeTrace(FloatArray(4) { -0.2f }, FloatArray(4) { 0.2f })
        val drawn = r.reduce(ScopeFrame(next, true, 0.2f, Timebase.MS_5, null, false), running, Timebase.MS_5, null)
        assertSame(next, drawn.trace)
        assertSame(readings, drawn.measurements)
        // 读数还没攒够，声音先断了一下
        val gap = r.reduce(ScopeFrame(null, false, 0.2f, Timebase.MS_5, null, false), running, Timebase.MS_5, null)
        assertNull(gap.trace)
        assertNull(gap.measurements)
        assertNull(r.reduce(ScopeFrame(next, true, 0.2f, Timebase.MS_5, null, false), running, Timebase.MS_5, null).measurements)
    }

    private fun tone(hz: Double): ScopeCapture {
        val rate = 48_000
        return ScopeCapture(FloatArray((ScopeMath.BUFFER_SECONDS * rate).toInt()) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }, rate)
    }

    @Test
    fun `holding again before anything new came brings the same hold back`() {
        val first = ScopeFreeze(tone(440.0), frame)
        val shown = ScopeUiState(Timebase.MS_5, trace, true, 0.1f, readings)
        assertSame(first, freezeOf(shown, first) { error("不该再拷采样") })
    }

    @Test
    fun `holding a new waveform measures it instead of keeping the old readings`() {
        val first = ScopeFreeze(tone(440.0), frame)
        val next = ScopeTrace(FloatArray(4) { -0.5f }, FloatArray(4) { 0.5f })
        val samples = tone(1000.0)
        val again = freezeOf(ScopeUiState(Timebase.MS_5, next, true, 0.2f, readings), first) { samples }!!
        assertSame(samples, again.capture)
        assertSame(next, again.frame.trace)
        val computed = again.frame.measurements!!
        assertEquals(20 * log10(0.5 / sqrt(2.0)), computed.rmsDbfs.toDouble(), 0.1)
        assertEquals(1.0f, computed.peakToPeak, 0.01f)
        // 读数已经是新的，就用屏幕上的
        val measured = readings.copy(rmsDbfs = -12f)
        assertSame(measured, freezeOf(ScopeUiState(Timebase.MS_5, next, true, 0.2f, measured), first) { samples }!!.frame.measurements)
        assertSame(readings, freezeOf(ScopeUiState(Timebase.MS_5, next, true, 0.2f, readings), null) { samples }!!.frame.measurements)
    }

    @Test
    fun `there is nothing to hold without a waveform or samples`() {
        assertNull(freezeOf(ScopeUiState(), null) { tone(440.0) })
        assertNull(freezeOf(ScopeUiState(Timebase.MS_5, trace, true, 0.1f, readings), null) { null })
    }

    @Test
    fun `the frozen frame does not outlive silence, a failure or another timebase`() {
        val silent = resumed().reduce(ScopeFrame(null, false, 0.1f, Timebase.MS_5, null, true), running, Timebase.MS_5, null)
        assertNull(silent.trace)
        assertNull(silent.measurements)
        assertTrue(silent.noSignal)

        val r = resumed()
        assertNull(r.reduce(null, MicStatus.Failed(MicFailure.OPEN_FAILED), Timebase.MS_5, null).trace)
        assertNull(r.reduce(null, MicStatus.Opening, Timebase.MS_5, null).trace)

        assertNull(resumed().reduce(null, MicStatus.Opening, Timebase.MS_20, null).trace)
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
