package dev.toolbox.feature.sound

import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 声级计页面在麦克风出错、恢复时的状态。 */
class SoundStateReducerTest {

    private val running = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "未处理")

    @Test
    fun `running shows the measurement and the actual source`() {
        val r = SoundStateReducer()
        val m = sampleMeasurement()
        val s = r.reduce(m, running, hint = false)
        assertSame(m, s.measurement)
        assertEquals(MicAudioSource.UNPROCESSED, s.audioSource)
        assertNull(s.failure)
    }

    @Test
    fun `a failure hides the last frame instead of pretending to measure`() {
        val r = SoundStateReducer()
        val m = sampleMeasurement()
        r.reduce(m, running, hint = false)
        val failed = r.reduce(m, MicStatus.Failed(MicFailure.STREAM_ERROR), hint = false)
        assertNull(failed.measurement)
        assertEquals(MicFailure.STREAM_ERROR, failed.failure)
    }

    @Test
    fun `after a retry the pre-failure measurement is not shown again`() {
        val r = SoundStateReducer()
        val old = sampleMeasurement(level = 50f)
        r.reduce(old, running, hint = false)
        r.reduce(old, MicStatus.Failed(MicFailure.OPEN_FAILED), hint = false)
        // 重试中、重新录音但新的一段还没到：combine 手里还是旧的那段
        assertNull(r.reduce(old, MicStatus.Opening, hint = false).measurement)
        assertNull(r.reduce(old, running, hint = false).measurement)
        val fresh = sampleMeasurement(level = 60f)
        assertSame(fresh, r.reduce(fresh, running, hint = false).measurement)
    }

    @Test
    fun `briefly resubscribing keeps the last reading`() {
        val r = SoundStateReducer()
        val m = sampleMeasurement()
        r.reduce(m, running, hint = false)
        // 重新订阅时 onStart 先发 null
        assertSame(m, r.reduce(null, MicStatus.Idle, hint = false).measurement)
    }
}
