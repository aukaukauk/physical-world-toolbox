package dev.toolbox.feature.datasource

import dev.toolbox.R
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicDetailModelTest {

    private val quiet = FloatArray(960) { 0.01f }
    private val clipped = FloatArray(960) { if (it == 5) 1f else 0.01f }
    private val running = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "未处理")

    @Test
    fun `clipping is remembered for one second`() {
        val first = micLiveStep(null, clipped, 0L)
        assertTrue(first.clipping)
        assertEquals(960, first.frameSamples)
        val later = micLiveStep(first, quiet, 900_000_000L)
        assertTrue(later.clipping)
        val gone = micLiveStep(later, quiet, 1_100_000_000L)
        assertFalse(gone.clipping)
        assertEquals(0L, gone.lastClipNanos)
        assertFalse(micLiveStep(null, quiet, 0L).clipping)
    }

    @Test
    fun `level follows the frame`() {
        assertEquals(-40f, micLiveStep(null, quiet, 0L).levelDbfs, 0.01f)
        assertEquals(AudioLevelMath.FLOOR_DBFS, micLiveStep(null, FloatArray(960), 0L).levelDbfs, 0f)
    }

    @Test
    fun `the page shows the source that actually opened`() {
        val live = micLiveStep(null, quiet, 0L)
        val state = micDetailState(MicDetailUiState(), active = true, live = live, status = running)
        assertEquals("未处理", state.sourceName)
        assertEquals(48_000, state.sampleRateHz)
        assertEquals(live, state.live)
        assertFalse(state.waiting)
    }

    @Test
    fun `a failure hides the last level`() {
        val live = micLiveStep(null, quiet, 0L)
        val state = micDetailState(MicDetailUiState(), active = true, live = live, status = MicStatus.Failed(MicFailure.STREAM_ERROR))
        assertNull(state.live)
        assertEquals(MicFailure.STREAM_ERROR, state.failure)
        assertNull(state.sourceName)
        assertFalse(state.waiting)
    }

    @Test
    fun `without permission nothing is shown and nothing is waited for`() {
        val state = micDetailState(MicDetailUiState(), active = false, live = micLiveStep(null, quiet, 0L), status = MicStatus.Idle)
        assertNull(state.live)
        assertNull(state.failure)
        assertFalse(state.waiting)
    }

    @Test
    fun `opening without frames is waiting`() {
        assertTrue(micDetailState(MicDetailUiState(), active = true, live = null, status = MicStatus.Opening).waiting)
    }

    @Test
    fun `digital silence is flagged`() {
        val silent = micDetailState(MicDetailUiState(), true, micLiveStep(null, FloatArray(960), 0L), running)
        assertTrue(silent.silent)
        assertFalse(micDetailState(MicDetailUiState(), true, micLiveStep(null, quiet, 0L), running).silent)
        assertFalse(MicDetailUiState().silent)
    }

    @Test
    fun `hardware fields show only what the source reports`() {
        val before = micInfoFields(MicDetailUiState())
        assertEquals(
            listOf(
                InfoKind.SAMPLE_RATE, InfoKind.BIT_DEPTH, InfoKind.CHANNELS, InfoKind.AUDIO_SOURCE, InfoKind.FRAME,
                InfoKind.CLIPPING,
            ),
            before.map { it.kind },
        )
        assertEquals(InfoValue.Missing, before[0].value)
        assertEquals(InfoValue.Missing, before[3].value)

        val after = micInfoFields(micDetailState(MicDetailUiState(), true, micLiveStep(null, clipped, 0L), running))
        assertEquals(InfoValue.Quantity("48", R.string.datasource_khz), after[0].value)
        assertEquals(InfoValue.Text("未处理"), after[3].value)
        assertEquals(InfoValue.Count(R.string.datasource_frame_samples, 960), after[4].value)
        assertEquals(InfoValue.Res(R.string.datasource_clipping_yes), after[5].value)

        val odd = micInfoFields(MicDetailUiState(sampleRateHz = 44_100))
        assertEquals(InfoValue.Quantity("44.1", R.string.datasource_khz), odd[0].value)
    }
}
