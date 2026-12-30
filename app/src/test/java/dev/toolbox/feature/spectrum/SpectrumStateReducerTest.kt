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
    private val view = SpectrumView.SPECTROGRAM

    private fun frame(nyquist: Float = 22_050f) = SpectrumFrame(
        bandDb = FloatArray(SpectrumMath.BANDS) { 40f },
        markDb = null,
        peak = SpectrumPeak(1000f, 60f),
        peakBand = 1,
        spectrogram = null,
        nyquistHz = nyquist,
        noSignal = false,
        clipping = false,
    )

    @Test
    fun `a fresh frame is shown with its own frequency range`() {
        val f = frame()
        val s = SpectrumStateReducer().reduce(f, running, view, 24_000f)
        assertSame(f, s.frame)
        assertEquals(22_050f, s.nyquistHz, 0f)
        assertEquals(view, s.view)
    }

    @Test
    fun `before recording the expected frequency range is shown`() {
        val s = SpectrumStateReducer().reduce(null, MicStatus.Opening, view, 24_000f)
        assertNull(s.frame)
        assertEquals(24_000f, s.nyquistHz, 0f)
    }

    @Test
    fun `failure hides the last frame and recovery waits for a new one`() {
        val r = SpectrumStateReducer()
        val f = frame()
        r.reduce(f, running, view, 24_000f)
        val failed = r.reduce(f, MicStatus.Failed(MicFailure.STREAM_ERROR), view, 24_000f)
        assertEquals(MicFailure.STREAM_ERROR, failed.failure)
        assertNull(failed.frame)
        val retried = r.reduce(f, MicStatus.Opening, view, 24_000f)
        assertNull(retried.frame)
        assertNull(retried.failure)
        val fresh = frame()
        assertSame(fresh, r.reduce(fresh, running, view, 24_000f).frame)
    }
}
