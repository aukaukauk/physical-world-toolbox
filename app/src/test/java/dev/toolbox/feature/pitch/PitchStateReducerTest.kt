package dev.toolbox.feature.pitch

import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchStateReducerTest {

    private val running = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "未处理")
    private val reading = PitchReading(frequencyHz = 440.0, midi = 69, cents = 0.0, centsShown = 0, clarity = 0.95f)
    private val output = PitchOutput(reading, PitchStatus.PITCHED)

    @Test
    fun `failure hides the last reading and recovery waits for a new one`() {
        val r = PitchStateReducer()
        assertEquals(reading, r.reduce(output, running, 0, null).reading)
        val failed = r.reduce(output, MicStatus.Failed(MicFailure.STREAM_ERROR), 0, null)
        assertEquals(MicFailure.STREAM_ERROR, failed.failure)
        assertNull(failed.reading)
        // 重试后新的一帧来之前，手里还是出错前那次输出：不显示
        val retried = r.reduce(output, MicStatus.Opening, 0, null)
        assertNull(retried.reading)
        assertEquals(PitchStatus.WAITING, retried.status)
        val fresh = PitchOutput(reading.copy(frequencyHz = 441.0), PitchStatus.PITCHED)
        assertEquals(441.0, r.reduce(fresh, running, 0, null).reading!!.frequencyHz, 1e-9)
    }

    @Test
    fun `locked reading wins and follows the reference`() {
        val r = PitchStateReducer()
        val locked = reading.copy(frequencyHz = 442.0, cents = 7.85, centsShown = 8)
        val s = r.reduce(null, MicStatus.Idle, 1, locked)
        assertTrue(s.locked)
        assertEquals(442, s.referenceHz)
        assertEquals(0, s.reading!!.centsShown)
        assertEquals(PitchStatus.PITCHED, s.status)
    }

    @Test
    fun `no output yet means waiting`() {
        val s = PitchStateReducer().reduce(null, MicStatus.Opening, 0, null)
        assertNull(s.reading)
        assertEquals(PitchStatus.WAITING, s.status)
        assertEquals(440, s.referenceHz)
    }
}
