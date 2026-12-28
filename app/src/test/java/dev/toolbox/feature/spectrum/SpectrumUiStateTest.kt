package dev.toolbox.feature.spectrum

import dev.toolbox.core.source.audio.MicFailure
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [SpectrumUiState.readsLike]：每 20 ms 就有一帧，只有图里的数在动时不算变。 */
class SpectrumUiStateTest {

    private fun bands(db: Float) = FloatArray(SpectrumMath.BANDS) { db }

    private fun frame(
        bandDb: FloatArray? = bands(40f),
        holdDb: FloatArray? = null,
        peak: SpectrumPeak? = SpectrumPeak(1000f, 60f),
        spectrogram: Spectrogram? = null,
        noSignal: Boolean = false,
        clipping: Boolean = false,
    ) = SpectrumFrame(
        axis = FrequencyAxis.LOG,
        averaging = Averaging.LIVE,
        bandDb = bandDb,
        holdDb = holdDb,
        peak = peak,
        peakBand = 22,
        spectrogram = spectrogram,
        binHz = 48_000f / 4096,
        nyquistHz = 24_000f,
        noSignal = noSignal,
        clipping = clipping,
    )

    private fun rows(db: Float) = Spectrogram(FrequencyAxis.LOG, listOf(bands(db)))

    @Test
    fun `new bars and new rows alone read the same`() {
        val old = SpectrumUiState(frame = frame(bands(40f), bands(50f), spectrogram = rows(40f)))
        val new = SpectrumUiState(frame = frame(bands(41f), bands(52f), spectrogram = rows(41f)))
        assertTrue(new.readsLike(old))
        assertTrue(SpectrumUiState().readsLike(SpectrumUiState()))
    }

    @Test
    fun `anything written on the page or deciding its layout counts`() {
        val old = SpectrumUiState(frame = frame())
        val changed = listOf(
            old.copy(frame = frame(peak = SpectrumPeak(1000f, 60.1f))),
            old.copy(frame = frame(peak = null)),
            old.copy(frame = frame(bandDb = null)),
            old.copy(frame = frame(holdDb = bands(50f))),
            old.copy(frame = frame(spectrogram = rows(40f))),
            old.copy(frame = frame(noSignal = true)),
            old.copy(frame = frame(clipping = true)),
            old.copy(frame = null),
            old.copy(settings = SpectrumSettings(view = SpectrumView.SPECTROGRAM)),
            old.copy(failure = MicFailure.OPEN_FAILED),
            old.copy(nyquistHz = 22_050f),
        )
        for (new in changed) {
            assertFalse("$new", new.readsLike(old))
            assertFalse("$new", old.readsLike(new))
        }
    }
}
