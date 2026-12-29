package dev.toolbox.ui.components

import dev.toolbox.core.record.RecordStopReason
import dev.toolbox.core.record.RecorderError
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class RecordingStripTest {

    private val recording = RecorderState.Recording("a", 1_000_000_000, 10, 100)
    private val saved = RecorderState.Saved("a", 10, 100, 1_000, RecordStopReason.USER, StopCause.USER)
    private val failed = RecorderState.Failed("a", RecorderError.WRITE_FAILED)

    @Test
    fun `only a finished or failed recording has something to say`() {
        assertSame(saved, recordingNotice(saved))
        assertSame(failed, recordingNotice(failed))
        for (state in listOf(RecorderState.Idle, RecorderState.Starting, recording, RecorderState.Saving("a"))) {
            assertNull(recordingNotice(state))
        }
    }

    @Test
    fun `the button text only changes kind between idle, running and saving`() {
        assertEquals(RecordButtonPhase.IDLE, recordButtonPhase(RecorderState.Idle))
        assertEquals(RecordButtonPhase.RUNNING, recordButtonPhase(RecorderState.Starting))
        assertEquals(RecordButtonPhase.RUNNING, recordButtonPhase(recording))
        assertEquals(RecordButtonPhase.RUNNING, recordButtonPhase(recording.copy(elapsedNanos = 61_000_000_000)))
        assertEquals(RecordButtonPhase.SAVING, recordButtonPhase(RecorderState.Saving("a")))
        assertEquals(RecordButtonPhase.IDLE, recordButtonPhase(saved))
        assertEquals(RecordButtonPhase.IDLE, recordButtonPhase(failed))
    }
}
