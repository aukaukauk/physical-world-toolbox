package dev.toolbox.feature.spectrum

import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SpectrumStateReducerTest {

    private val running = MicStatus.Running(MicAudioSource.UNPROCESSED, 44_100, "未处理")
    private val settings = SpectrumSettings(axis = FrequencyAxis.LINEAR)

    private fun frame(nyquist: Float = 22_050f) = SpectrumFrame(
        axis = FrequencyAxis.LINEAR,
        averaging = Averaging.LIVE,
        bandDb = FloatArray(SpectrumMath.BANDS) { 40f },
        holdDb = null,
        peak = SpectrumPeak(1000f, 60f),
        peakBand = 1,
        spectrogram = null,
        binHz = 44_100f / 4096,
        nyquistHz = nyquist,
        noSignal = false,
        clipping = false,
    )

    @Test
    fun `a fresh frame is shown with the source and its calibration`() {
        val f = frame()
        val s = SpectrumStateReducer().reduce(
            f, running, settings, false,
            mapOf(MicAudioSource.UNPROCESSED to -2.5f, MicAudioSource.VOICE_RECOGNITION to 4f),
            MicAudioSource.VOICE_RECOGNITION, 24_000f,
        )
        assertSame(f, s.frame)
        assertEquals("未处理", s.sourceName)
        // 按实际在用的音源取偏移，不是预计的那个
        assertEquals(-2.5f, s.calibrationDb, 0f)
        assertEquals(22_050f, s.nyquistHz, 0f)
        assertEquals(settings, s.settings)
    }

    @Test
    fun `before recording the expected source's calibration is shown`() {
        val s = SpectrumStateReducer().reduce(
            null, MicStatus.Opening, settings, true,
            mapOf(MicAudioSource.VOICE_RECOGNITION to 4f),
            MicAudioSource.VOICE_RECOGNITION, 24_000f,
        )
        assertNull(s.frame)
        assertNull(s.sourceName)
        assertEquals(4f, s.calibrationDb, 0f)
        assertEquals(24_000f, s.nyquistHz, 0f)
        assertEquals(true, s.recordHint)
    }

    @Test
    fun `failure hides the last frame and recovery waits for a new one`() {
        val r = SpectrumStateReducer()
        val f = frame()
        r.reduce(f, running, settings, false, emptyMap(), null, 24_000f)
        val failed = r.reduce(f, MicStatus.Failed(MicFailure.STREAM_ERROR), settings, false, emptyMap(), null, 24_000f)
        assertEquals(MicFailure.STREAM_ERROR, failed.failure)
        assertNull(failed.frame)
        val retried = r.reduce(f, MicStatus.Opening, settings, false, emptyMap(), null, 24_000f)
        assertNull(retried.frame)
        assertNull(retried.failure)
        val fresh = frame()
        assertSame(fresh, r.reduce(fresh, running, settings, false, emptyMap(), null, 24_000f).frame)
    }
}
