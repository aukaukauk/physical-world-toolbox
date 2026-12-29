package dev.toolbox.feature.pitch

import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchStateReducerTest {

    private val running = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "未处理")
    private val reading = PitchReading(frequencyHz = 440.0, midi = 69, cents = 0.0, centsShown = 0, clarity = 0.95f)
    private val output = PitchOutput(reading, PitchStatus.PITCHED)
    private val empty = PitchHistory().snapshot()
    private val spoken = PitchHistory().let { h ->
        repeat(39) { h.update(PitchFrame(PitchFrameStatus.PITCHED, PitchEstimate(200.0, 0.95f), 0.95f, 0.02)) }
        h.snapshot()
    }

    private fun PitchStateReducer.on(
        output: PitchOutput?,
        status: MicStatus = running,
        reference: Int = 0,
        paused: Boolean = false,
        history: PitchHistorySnapshot = empty,
    ) = reduce(PitchUpdate(output, history), status, PitchView.CURVE, reference, paused)

    @Test
    fun `failure hides everything and recovery waits for a new reading`() {
        val r = PitchStateReducer()
        assertEquals(reading, r.on(output).reading)
        val failed = r.on(output, MicStatus.Failed(MicFailure.STREAM_ERROR), history = spoken)
        assertEquals(MicFailure.STREAM_ERROR, failed.failure)
        assertNull(failed.reading)
        assertNull(failed.stats)
        assertEquals(PitchView.CURVE, failed.view)
        // 重试后新的一帧来之前，手里还是出错前那次输出：不显示
        val retried = r.on(output, MicStatus.Opening)
        assertNull(retried.reading)
        assertEquals(PitchStatus.WAITING, retried.status)
        val fresh = PitchOutput(reading.copy(frequencyHz = 441.0), PitchStatus.PITCHED)
        assertEquals(441.0, r.on(fresh).reading!!.frequencyHz, 1e-9)
    }

    @Test
    fun `paused reading stays and follows the reference`() {
        val r = PitchStateReducer()
        val held = PitchOutput(reading.copy(frequencyHz = 442.0, cents = 7.85, centsShown = 8), PitchStatus.PITCHED)
        val s = r.on(held, MicStatus.Idle, reference = 1, paused = true, history = spoken)
        assertTrue(s.paused)
        assertEquals(442, s.referenceHz)
        assertEquals(0, s.reading!!.centsShown)
        assertEquals(PitchStatus.PITCHED, s.status)
        assertNotNull(s.stats)
        assertTrue(s.hasData)
    }

    @Test
    fun `no output yet means waiting`() {
        val s = PitchStateReducer().on(null, MicStatus.Opening)
        assertNull(s.reading)
        assertEquals(PitchStatus.WAITING, s.status)
        assertEquals(440, s.referenceHz)
        assertFalse(s.hasData)
    }

    /** 安静时每 20 ms 也有一份新的分析结果；拼出来的状态得一样，页面才不用跟着醒。 */
    @Test
    fun `quiet frames give equal states`() {
        val history = PitchHistory()
        val tracker = PitchTracker()
        val r = PitchStateReducer()
        val quiet = PitchFrame(PitchFrameStatus.QUIET, null, null, 0.02)
        val states = List(100) { r.on(tracker.update(quiet), history = history.update(quiet)) }
        assertEquals(1, states.distinct().size)
        assertEquals(PitchStatus.QUIET, states.first().status)
        assertFalse(states.first().hasData)
    }

    @Test
    fun `a curve can be cleared before there are stats`() {
        val history = PitchHistory()
        val frame = PitchFrame(PitchFrameStatus.PITCHED, PitchEstimate(200.0, 0.95f), 0.95f, 0.02)
        val s = PitchStateReducer().on(null, history = history.update(frame))
        assertNull(s.stats)
        assertTrue(s.traced)
        assertTrue(s.hasData)
    }

    @Test
    fun `a held reading alone can be cleared, a live one cannot`() {
        assertTrue(PitchUiState(reading = reading, paused = true).hasData)
        assertFalse(PitchUiState(reading = reading).hasData)
    }
}
