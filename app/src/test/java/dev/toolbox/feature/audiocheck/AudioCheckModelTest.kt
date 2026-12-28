package dev.toolbox.feature.audiocheck

import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.source.audio.MicFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioCheckModelTest {

    private val result = ResponseResult(
        bands = emptyList(),
        upperLimitHz = 18_500.0,
        nearUltrasoundDb = -24.0,
        highDb = -6.0,
        clipped = false,
        gated = true,
    )

    // ── 状态转换 ──

    @Test
    fun `starting clears the old note, failure and stop reason but keeps the curve`() {
        val before = CheckMeasure(
            result = result,
            note = CheckNote.Gap,
            failure = MicFailure.STREAM_ERROR,
            stopReason = StopReason.FOCUS_LOST,
        )
        val m = before.started()
        assertTrue(m.measuring)
        assertEquals(result, m.result)
        assertNull(m.note)
        assertNull(m.failure)
        assertNull(m.stopReason)
        assertEquals(CheckStatus.MEASURING, m.status)
    }

    @Test
    fun `a finished measurement shows its result, not hearing the sweep clears it`() {
        val done = CheckMeasure().started().finished(ResponseOutcome.Measured(result))
        assertFalse(done.measuring)
        assertEquals(result, done.result)
        assertEquals(CheckStatus.DONE, done.status)
        val deaf = done.started().finished(ResponseOutcome.NotHeard)
        assertFalse(deaf.measuring)
        // 没录到不抹掉上一次的结果
        assertEquals(result, deaf.result)
        assertEquals(CheckNote.NotHeard, deaf.note)
        assertEquals(CheckStatus.NOT_HEARD, deaf.status)
        // 再测一次成功，说明行回到默认
        val again = deaf.started().finished(ResponseOutcome.Measured(result))
        assertNull(again.note)
        assertEquals(CheckStatus.DONE, again.status)
    }

    @Test
    fun `zero media volume does not start and reads as not heard`() {
        val m = CheckMeasure(result = result, stopReason = StopReason.FOCUS_LOST).volumeZero()
        assertFalse(m.measuring)
        assertEquals(result, m.result)
        assertNull(m.stopReason)
        assertEquals(CheckNote.VolumeZero, m.note)
        assertEquals(CheckStatus.NOT_HEARD, m.status)
    }

    @Test
    fun `a saved result is shown unless a new one is already there`() {
        val loading = CheckMeasure(restored = false)
        assertEquals(CheckMeasure(result = result), loading.restored(result))
        assertEquals(CheckMeasure(), loading.restored(null))
        val fresh = result.copy(upperLimitHz = 16_000.0)
        assertEquals(fresh, loading.copy(result = fresh).restored(result).result)
    }

    @Test
    fun `aborting keeps the previous result`() {
        val withResult = CheckMeasure(result = result).started()
        val routed = withResult.routeChanged(OutputRoute.BLUETOOTH)
        assertFalse(routed.measuring)
        assertEquals(result, routed.result)
        assertEquals(CheckNote.RouteChanged(OutputRoute.BLUETOOTH), routed.note)
        assertEquals(CheckStatus.DONE, routed.status)

        val gap = CheckMeasure().started().gap()
        assertFalse(gap.measuring)
        assertEquals(CheckNote.Gap, gap.note)
        assertEquals(CheckStatus.IDLE, gap.status)

        val stopped = withResult.outputStopped(StopReason.FOCUS_LOST)
        assertFalse(stopped.measuring)
        assertEquals(StopReason.FOCUS_LOST, stopped.stopReason)
        assertEquals(result, stopped.result)

        val user = withResult.stopped()
        assertFalse(user.measuring)
        assertEquals(result, user.result)
        assertNull(user.note)
        assertEquals(CheckStatus.DONE, stopped.status)
        assertEquals(CheckStatus.DONE, user.status)
    }

    @Test
    fun `aborting without a previous result reads as not measured yet`() {
        val fresh = CheckMeasure().started()
        val routed = fresh.routeChanged(OutputRoute.WIRED)
        assertFalse(routed.measuring)
        assertNull(routed.result)
        assertEquals(CheckStatus.IDLE, routed.status)
        val lost = fresh.outputStopped(StopReason.FOCUS_LOST)
        assertNull(lost.result)
        assertEquals(CheckStatus.IDLE, lost.status)
        val user = fresh.stopped()
        assertNull(user.result)
        assertEquals(CheckStatus.IDLE, user.status)
    }

    @Test
    fun `a microphone failure stops the measurement`() {
        val m = CheckMeasure().started().micFailed(MicFailure.OPEN_FAILED)
        assertFalse(m.measuring)
        assertEquals(MicFailure.OPEN_FAILED, m.failure)
        // 重试就是重新开始：出错面板收起
        assertNull(m.started().failure)
    }

    @Test
    fun `the button works while measuring and needs the speaker and a microphone otherwise`() {
        assertTrue(AudioCheckUiState().canToggle)
        assertFalse(AudioCheckUiState(route = OutputRoute.WIRED).canToggle)
        assertFalse(AudioCheckUiState(hasMicrophone = false).canToggle)
        assertTrue(AudioCheckUiState(route = OutputRoute.WIRED, measure = CheckMeasure(measuring = true)).canToggle)
        // 出错面板的「重试」跟主按钮同一个条件：出错后接上耳机，不能再开始
        val failed = CheckMeasure(failure = MicFailure.OPEN_FAILED)
        assertTrue(AudioCheckUiState(measure = failed).canToggle)
        assertFalse(AudioCheckUiState(route = OutputRoute.BLUETOOTH, measure = failed).canToggle)
        assertTrue(AudioCheckUiState(route = OutputRoute.BLUETOOTH).externalOutput)
        assertFalse(AudioCheckUiState(route = OutputRoute.EARPIECE).externalOutput)
    }

    // ── 录音会话 ──

    private val rate = 48_000
    private val frame = rate / 50
    private val frameNanos = 20_000_000L

    @Test
    fun `a session is done after six seconds of audio`() {
        val session = MeasureSession()
        var steps = 0
        var step: SessionStep
        do {
            step = session.push(FloatArray(frame), rate, 1_000_000_000L + steps * frameNanos)
            steps++
        } while (step == SessionStep.CONTINUE && steps < 1_000)
        assertEquals(SessionStep.DONE, step)
        // 6.05 s ÷ 20 ms = 302.5 帧，第 303 帧收满
        assertEquals(303, steps)
        // 全是静音：没录到
        assertEquals(ResponseOutcome.NotHeard, session.finish())
    }

    @Test
    fun `a dropped stretch of audio or a new sample rate aborts the session`() {
        val gap = MeasureSession()
        assertEquals(SessionStep.CONTINUE, gap.push(FloatArray(frame), rate, 0L))
        assertEquals(SessionStep.CONTINUE, gap.push(FloatArray(frame), rate, frameNanos))
        assertEquals(SessionStep.GAP, gap.push(FloatArray(frame), rate, 2 * frameNanos + 200_000_000L))

        val switched = MeasureSession()
        assertEquals(SessionStep.CONTINUE, switched.push(FloatArray(frame), rate, 0L))
        assertEquals(SessionStep.GAP, switched.push(FloatArray(882), 44_100, frameNanos))
    }

    @Test
    fun `finishing before any audio is not heard`() {
        assertEquals(ResponseOutcome.NotHeard, MeasureSession().finish())
    }
}
