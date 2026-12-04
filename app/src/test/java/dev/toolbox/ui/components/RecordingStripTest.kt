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

    /** 按顺序走一遍状态，返回每一步状态条显示的东西。 */
    private fun run(vararg states: RecorderState): List<RecorderState?> {
        var shown: RecorderState? = null
        return states.map { recordingStrip(it, shown).also { s -> shown = s } }
    }

    @Test
    fun `a normal recording expands, swaps to saved, then collapses`() {
        val strips = run(RecorderState.Idle, RecorderState.Starting, recording, RecorderState.Saving("a"), saved, RecorderState.Idle)
        assertNull(strips[0])
        // 正在开始：之前什么都没有，就还是没有（等录制中再展开）
        assertNull(strips[1])
        assertSame(recording, strips[2])
        // 正在保存：录制中的条留着，不先收起；到「已保存」时原地换内容
        assertSame(recording, strips[3])
        assertSame(saved, strips[4])
        assertNull(strips[5])
    }

    @Test
    fun `starting again over a saved notice keeps the strip up`() {
        val strips = run(saved, RecorderState.Starting, recording)
        assertSame(saved, strips[1])
        assertSame(recording, strips[2])
    }

    @Test
    fun `failures show and a dismissed failure collapses`() {
        val strips = run(RecorderState.Starting, failed, RecorderState.Idle)
        assertNull(strips[0])
        assertSame(failed, strips[1])
        assertNull(strips[2])
    }

    @Test
    fun `live updates stay on the same strip kind`() {
        val later = recording.copy(elapsedNanos = 2_000_000_000, rows = 20, bytes = 200)
        val strips = run(recording, later)
        assertEquals(strips[0]!!::class, strips[1]!!::class)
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
