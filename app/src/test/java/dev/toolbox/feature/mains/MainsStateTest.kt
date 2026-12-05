package dev.toolbox.feature.mains

import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MainsStateTest {

    private val running = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "未处理")

    private val good = MainsEstimate(49.987, MainsQuality.GOOD, listOf(2, 4), 26.0, 3)
    private val single = MainsEstimate(50.01, MainsQuality.SINGLE, listOf(2), 18.0, 2)

    private fun frame(
        outcome: MainsOutcome?,
        seconds: Int = 8,
        noSignal: Boolean = false,
        restarted: Boolean = false,
        fresh: Boolean = true,
        timeMillis: Long = 10_000,
    ) = MainsFrame(outcome, seconds, noSignal, restarted, fresh, timeMillis * 1_000_000)

    private fun view(frame: MainsFrame, nominalHz: Int = 50, history: List<MainsPoint> = emptyList()) =
        MainsView(frame, history, nominalHz)

    // ---- 状态标签和提示 ----

    @Test
    fun `before the first frame it is collecting with four seconds to go`() {
        val s = MainsUiState()
        assertEquals(MainsStatus.COLLECTING, s.status)
        assertEquals(MainsHint.COLLECTING, s.hint)
        assertEquals(MainsMath.MIN_SECONDS, s.secondsToGo)
        assertNull(s.estimate)
        assertNull(s.deviationHz)
        assertNull(s.scalePosition)
    }

    @Test
    fun `seconds to go counts down and never reaches zero`() {
        assertEquals(3, MainsUiState(frame = frame(null, seconds = 1)).secondsToGo)
        assertEquals(1, MainsUiState(frame = frame(null, seconds = 3)).secondsToGo)
        assertEquals(1, MainsUiState(frame = frame(null, seconds = 9)).secondsToGo)
    }

    @Test
    fun `a good reading is tracking and has no hint`() {
        val s = MainsUiState(frame = frame(MainsOutcome.Reading(good)))
        assertEquals(MainsStatus.TRACKING, s.status)
        assertNull(s.hint)
        assertEquals(-0.013, s.deviationHz!!, 1e-9)
        assertEquals(MainsMath.scalePosition(49.987, 50), s.scalePosition!!, 0f)
    }

    @Test
    fun `single line and the ambiguous 300 Hz line both say only one line`() {
        val one = MainsUiState(frame = frame(MainsOutcome.Reading(single)))
        assertEquals(MainsStatus.SINGLE, one.status)
        assertNull(one.hint)
        val ambiguous = MainsUiState(frame = frame(MainsOutcome.Ambiguous))
        assertEquals(MainsStatus.SINGLE, ambiguous.status)
        assertEquals(MainsHint.AMBIGUOUS, ambiguous.hint)
        assertNull(ambiguous.estimate)
    }

    @Test
    fun `none and conflict have their own status and hint`() {
        val none = MainsUiState(frame = frame(MainsOutcome.None))
        assertEquals(MainsStatus.NONE, none.status)
        assertEquals(MainsHint.NONE, none.hint)
        val conflict = MainsUiState(frame = frame(MainsOutcome.Conflict))
        assertEquals(MainsStatus.CONFLICT, conflict.status)
        assertEquals(MainsHint.CONFLICT, conflict.hint)
    }

    @Test
    fun `silence wins over collecting`() {
        val s = MainsUiState(frame = frame(null, seconds = 0, noSignal = true))
        assertEquals(MainsStatus.NO_SIGNAL, s.status)
        assertEquals(MainsHint.NO_SIGNAL, s.hint)
    }

    @Test
    fun `collecting again after a gap says so`() {
        val s = MainsUiState(frame = frame(null, seconds = 1, restarted = true))
        assertEquals(MainsStatus.COLLECTING, s.status)
        assertEquals(MainsHint.RESTARTED, s.hint)
    }

    @Test
    fun `nominal index follows the setting`() {
        assertEquals(0, MainsUiState(nominalHz = 50).nominalIndex)
        assertEquals(1, MainsUiState(nominalHz = 60).nominalIndex)
    }

    // ---- 历史 ----

    @Test
    fun `history keeps readings and one break per run of missing seconds`() {
        val h = MainsHistory()
        h.add(frame(null, seconds = 1, timeMillis = 1_000)) // 开头没有读数：不记断点
        h.add(frame(MainsOutcome.Reading(good), timeMillis = 2_000))
        h.add(frame(MainsOutcome.Reading(good), fresh = false, timeMillis = 2_500)) // 不是每秒的结论：忽略
        h.add(frame(MainsOutcome.None, timeMillis = 3_000))
        h.add(frame(MainsOutcome.Conflict, timeMillis = 4_000))
        h.add(frame(MainsOutcome.Reading(single), timeMillis = 5_000))
        val points = h.snapshot()
        // 连着两秒没有读数只留一个断点，时间是其中最新的那一秒
        assertEquals(listOf(2_000L, 4_000L, 5_000L), points.map { it.timeMillis })
        assertEquals(49.987, points[0].hz, 0.0)
        assertTrue(points[1].hz.isNaN())
        assertEquals(50.01, points[2].hz, 0.0)
    }

    @Test
    fun `history drops the oldest points past its capacity`() {
        val h = MainsHistory(capacity = 3)
        for (i in 1..5) h.add(frame(MainsOutcome.Reading(good), timeMillis = i * 1_000L))
        assertEquals(listOf(3_000L, 4_000L, 5_000L), h.snapshot().map { it.timeMillis })
    }

    @Test
    fun `swing on the state needs ten readings in the last minute`() {
        val points = List(10) { MainsPoint(it * 1_000L, 50.0 + it * 0.002) }
        val reading = frame(MainsOutcome.Reading(good))
        assertEquals(0.018, MainsUiState(frame = reading, history = points).swingHz!!, 1e-9)
        assertNull(MainsUiState(frame = reading, history = points.drop(1)).swingHz)
    }

    @Test
    fun `swing is blank whenever there is no reading right now`() {
        val points = List(10) { MainsPoint(it * 1_000L, 50.0 + it * 0.002) }
        assertNull(MainsUiState(frame = frame(MainsOutcome.None), history = points).swingHz)
        assertNull(MainsUiState(frame = frame(MainsOutcome.Conflict), history = points).swingHz)
        assertNull(MainsUiState(history = points).swingHz)
    }

    @Test
    fun `a long break moves the break point forward and lets old readings slide out`() {
        val h = MainsHistory()
        for (i in 1..10) h.add(frame(MainsOutcome.Reading(good), timeMillis = i * 1_000L))
        for (i in 11..100) h.add(frame(MainsOutcome.None, timeMillis = i * 1_000L))
        val points = h.snapshot()
        assertEquals(11, points.size) // 十个读数 + 一个断点
        assertTrue(points.last().hz.isNaN())
        assertEquals(100_000L, points.last().timeMillis)
        // 只看历史本身：断开 90 秒后，一分钟窗口里已经没有读数
        assertNull(MainsMath.swing(points))
        assertNull(MainsUiState(history = points).swingHz)
        // 恢复后接着记，前面仍然只有那一个断点
        h.add(frame(MainsOutcome.Reading(single), timeMillis = 101_000))
        val after = h.snapshot()
        assertEquals(12, after.size)
        assertEquals(100_000L, after[10].timeMillis)
        assertEquals(50.01, after.last().hz, 0.0)
    }

    // ---- 归约 ----

    @Test
    fun `reducer passes the view through`() {
        val r = MainsStateReducer()
        val v = view(frame(MainsOutcome.Reading(good)), history = listOf(MainsPoint(1, 49.987)))
        val s = r.reduce(v, running, 50)
        assertSame(v.frame, s.frame)
        assertEquals(v.history, s.history)
        assertEquals(50, s.nominalHz)
        assertNull(s.failure)
    }

    @Test
    fun `no view yet is the waiting state`() {
        val s = MainsStateReducer().reduce(null, MicStatus.Idle, 60, available = true)
        assertNull(s.frame)
        assertEquals(60, s.nominalHz)
        assertEquals(MainsStatus.COLLECTING, s.status)
    }

    @Test
    fun `microphone failure shows only the reason and the old view never comes back`() {
        val r = MainsStateReducer()
        val v = view(frame(MainsOutcome.Reading(good)))
        r.reduce(v, running, 50)
        val failed = r.reduce(v, MicStatus.Failed(MicFailure.STREAM_ERROR), 50)
        assertEquals(MicFailure.STREAM_ERROR, failed.failure)
        assertNull(failed.frame)
        // 重试成功，但新的分析还没来：不显示出错前那一份
        val recovered = r.reduce(v, running, 50)
        assertNull(recovered.failure)
        assertNull(recovered.frame)
        val fresh = view(frame(null, seconds = 0))
        assertSame(fresh.frame, r.reduce(fresh, running, 50).frame)
    }

    @Test
    fun `a view for the old nominal is not shown after switching`() {
        val r = MainsStateReducer()
        val old = view(frame(MainsOutcome.Reading(good)), nominalHz = 50, history = listOf(MainsPoint(1, 49.987)))
        val s = r.reduce(old, running, 60)
        assertNull(s.frame)
        assertTrue(s.history.isEmpty())
        assertEquals(60, s.nominalHz)
    }

    @Test
    fun `without a microphone the state says unavailable`() {
        val s = MainsStateReducer().reduce(null, MicStatus.Idle, 50, available = false)
        assertEquals(false, s.available)
    }
}
