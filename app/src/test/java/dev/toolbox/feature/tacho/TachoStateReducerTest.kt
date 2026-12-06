package dev.toolbox.feature.tacho

import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.feature.spectrum.FrequencyAxis
import dev.toolbox.feature.spectrum.SpectrumMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TachoStateReducerTest {

    private val running = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "未处理")

    private fun line(hz: Double, score: Double) =
        SpectralLine(hz, prominenceDb = score, harmonics = 0, score = score, nearMains = false)

    private fun frame(vararg lines: SpectralLine, ready: Boolean = true) = TachoFrame(
        lines = lines.toList(),
        ready = ready,
        bandDb = FloatArray(40) { 30f },
        binHz = 48_000.0 / 32_768,
        nyquistHz = 24_000f,
        noSignal = false,
        clipping = false,
        fill = if (ready) 1f else 0.5f,
    )

    /** 分析器在数字静音时发的帧：没就绪、没有谱线，缓冲已清空。 */
    private fun silentFrame() = TachoFrame(
        lines = emptyList(),
        ready = false,
        bandDb = null,
        binHz = 48_000.0 / 32_768,
        nyquistHz = 24_000f,
        noSignal = true,
        clipping = false,
        fill = 0f,
    )

    @Test
    fun `a ready frame gives the auto pick and its rpm`() {
        val r = TachoStateReducer()
        val f = frame(line(105.0, 30.0), line(300.0, 15.0))
        val s = r.reduce(f, running, TachoSettings(count = 7))
        assertSame(f, s.frame)
        assertEquals(105.0, s.picked!!.frequencyHz, 0.0)
        assertFalse(s.manual)
        assertEquals(900.0, s.rpm!!, 1e-9)
        assertEquals(TachoStatus.AUTO, s.status)
        assertNull(s.hint)
        assertEquals(1.46484375 * 60 / 7, s.stepRpm!!, 1e-9)
    }

    @Test
    fun `a frame that is still filling picks nothing`() {
        val s = TachoStateReducer().reduce(frame(ready = false), running, TachoSettings())
        assertNull(s.picked)
        assertNull(s.rpm)
        assertEquals(TachoStatus.FILLING, s.status)
        assertEquals(TachoHint.FILLING, s.hint)
    }

    @Test
    fun `a ready frame without lines says there is none`() {
        val s = TachoStateReducer().reduce(frame(), running, TachoSettings())
        assertEquals(TachoStatus.NONE, s.status)
        assertEquals(TachoHint.NONE, s.hint)
    }

    @Test
    fun `microphone failure gives only the reason`() {
        val r = TachoStateReducer()
        val f = frame(line(105.0, 30.0))
        r.reduce(f, running, TachoSettings())
        val s = r.reduce(f, MicStatus.Failed(MicFailure.STREAM_ERROR), TachoSettings())
        assertEquals(MicFailure.STREAM_ERROR, s.failure)
        assertNull(s.frame)
        assertNull(s.picked)
        assertNull(s.rpm)
    }

    @Test
    fun `after a failure the frame from before is not shown again`() {
        val r = TachoStateReducer()
        val old = frame(line(105.0, 30.0))
        r.reduce(old, running, TachoSettings())
        r.reduce(old, MicStatus.Failed(MicFailure.STREAM_ERROR), TachoSettings())
        val recovered = r.reduce(old, running, TachoSettings())
        assertNull(recovered.frame)
        assertNull(recovered.picked)
        val fresh = frame(line(210.0, 30.0))
        assertEquals(210.0, r.reduce(fresh, running, TachoSettings()).picked!!.frequencyHz, 0.0)
    }

    @Test
    fun `held keeps the reading and the list when new frames come`() {
        val r = TachoStateReducer()
        val first = frame(line(105.0, 30.0), line(300.0, 15.0))
        r.reduce(first, running, TachoSettings())
        val held = TachoSettings(held = true)
        r.reduce(first, running, held)
        val s = r.reduce(frame(line(200.0, 40.0)), running, held)
        assertTrue(s.held)
        assertEquals(TachoStatus.HELD, s.status)
        assertSame(first, s.frame)
        assertEquals(105.0, s.picked!!.frequencyHz, 0.0)
        // 松开后等下一次分析
        val next = frame(line(200.0, 40.0))
        assertEquals(200.0, r.reduce(next, running, TachoSettings()).picked!!.frequencyHz, 0.0)
    }

    @Test
    fun `changing the kind or count converts at once`() {
        val r = TachoStateReducer()
        val f = frame(line(105.0, 30.0))
        assertEquals(6300.0, r.reduce(f, running, TachoSettings(count = 1)).rpm!!, 1e-9)
        assertEquals(900.0, r.reduce(f, running, TachoSettings(count = 7)).rpm!!, 1e-9)
        assertEquals(
            105.0 * 60 / 2,
            r.reduce(f, running, TachoSettings(kind = TachoKind.FOUR_STROKE, count = 4)).rpm!!,
            1e-9,
        )
        // 锁定时也照新的每转次数换算
        assertEquals(105.0 * 60 / 3, r.reduce(f, running, TachoSettings(count = 3, held = true)).rpm!!, 1e-9)
    }

    @Test
    fun `selecting a line applies on the current frame and selecting again goes back to auto`() {
        val r = TachoStateReducer()
        val f = frame(line(105.0, 30.0), line(300.0, 15.0))
        val auto = r.reduce(f, running, TachoSettings())
        assertEquals(105.0, auto.picked!!.frequencyHz, 0.0)

        val manual = r.reduce(f, running, TachoSettings(request = LineRequest(1, auto.selectionFor(f.lines[1]))))
        assertTrue(manual.manual)
        assertEquals(TachoStatus.MANUAL, manual.status)
        assertEquals(300.0, manual.picked!!.frequencyHz, 0.0)
        assertTrue(manual.isPicked(f.lines[1]))

        // 再点同一条：回到自动
        assertNull(manual.selectionFor(f.lines[1]))
        val back = r.reduce(f, running, TachoSettings(request = LineRequest(2, manual.selectionFor(f.lines[1]))))
        assertFalse(back.manual)
        assertEquals(105.0, back.picked!!.frequencyHz, 0.0)
    }

    @Test
    fun `clicking the selected row goes back to auto even after the next analysis moved the line`() {
        val r = TachoStateReducer()
        val settings = TachoSettings(request = LineRequest(1, 105.2))
        val drawn = r.reduce(frame(line(105.2137, 30.0), line(300.0, 15.0)), running, settings)
        assertTrue(drawn.isPicked(drawn.lines[0]))
        // 新的一次分析把插值频率挪了一点，界面上还是上一份
        val moved = frame(line(105.2149, 30.0), line(300.0, 15.0))
        assertEquals(105.2149, r.reduce(moved, running, settings).picked!!.frequencyHz, 0.0)
        val back = r.reduce(moved, running, TachoSettings(request = LineRequest(2, drawn.selectionFor(drawn.lines[0]))))
        assertFalse(back.manual)
        assertEquals(TachoStatus.AUTO, back.status)
    }

    @Test
    fun `a manual line from before the source dropped is not shown again`() {
        val r = TachoStateReducer()
        val settings = TachoSettings(request = LineRequest(1, 300.0))
        r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, settings)
        r.reduce(null, running, settings)
        val back = r.reduce(frame(line(105.0, 30.0)), running, settings)
        assertNull(back.picked)
        assertTrue(back.manual)
        assertFalse(back.lost)
        assertEquals(TachoHint.SEARCHING, back.hint)
    }

    @Test
    fun `a manual line from before the analysis started over is not shown again`() {
        val r = TachoStateReducer()
        val settings = TachoSettings(request = LineRequest(1, 300.0))
        r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, settings)
        r.reduce(frame(ready = false), running, settings)
        val ready = r.reduce(frame(line(105.0, 30.0)), running, settings)
        assertNull(ready.picked)
        assertEquals(TachoHint.SEARCHING, ready.hint)
        // 没找到的次数从头数：再过满 15 次才算丢
        var s = ready
        repeat(LineFollower.LOST_UPDATES - 2) { s = r.reduce(frame(line(105.0, 30.0)), running, settings) }
        assertFalse(s.lost)
        assertTrue(r.reduce(frame(line(105.0, 30.0)), running, settings).lost)
    }

    @Test
    fun `a manual line from before holding is not shown after releasing`() {
        val r = TachoStateReducer()
        val settings = TachoSettings(request = LineRequest(1, 300.0))
        r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, settings)
        val held = settings.copy(held = true)
        r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, held)
        r.reduce(frame(line(105.0, 30.0)), running, held)
        val released = r.reduce(frame(line(105.0, 30.0)), running, settings)
        assertNull(released.picked)
        assertTrue(released.manual)
        assertEquals(TachoHint.SEARCHING, released.hint)
    }

    @Test
    fun `a manual line that goes away is reported lost`() {
        val r = TachoStateReducer()
        val settings = TachoSettings(request = LineRequest(1, 300.0))
        r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, settings)
        var s = r.reduce(frame(line(105.0, 30.0)), running, settings)
        repeat(LineFollower.LOST_UPDATES - 1) { s = r.reduce(frame(line(105.0, 30.0)), running, settings) }
        assertTrue(s.lost)
        assertNull(s.picked)
        assertEquals(TachoStatus.LOST, s.status)
        assertEquals(TachoHint.LOST, s.hint)
    }

    @Test
    fun `the same frame with changed settings does not count as a new analysis`() {
        val r = TachoStateReducer()
        val settings = TachoSettings(request = LineRequest(1, 300.0))
        r.reduce(frame(line(300.0, 15.0)), running, settings)
        val gone = frame(line(105.0, 30.0))
        repeat(40) { i -> r.reduce(gone, running, settings.copy(count = 1 + i % 3)) }
        // 只有一次新的分析，算一次没找到，没有丢
        assertFalse(r.reduce(gone, running, settings).lost)
    }

    @Test
    fun `picked band follows the line`() {
        val edges = SpectrumMath.bandEdges(FrequencyAxis.LOG, 24_000f)
        val low = TachoStateReducer().reduce(frame(line(105.0, 30.0)), running, TachoSettings())
        assertEquals(SpectrumMath.bandOf(105f, edges), low.pickedBand)
        val high = TachoStateReducer().reduce(frame(line(2000.0, 30.0)), running, TachoSettings())
        assertEquals(SpectrumMath.bandOf(2000f, edges), high.pickedBand)
        assertNotEquals(low.pickedBand, high.pickedBand)
        assertEquals(-1, TachoUiState().pickedBand)
    }

    @Test
    fun `digital silence says no signal instead of filling`() {
        val s = TachoStateReducer().reduce(silentFrame(), running, TachoSettings())
        assertNull(s.picked)
        assertEquals(TachoStatus.NO_SIGNAL, s.status)
        assertEquals(TachoHint.NO_SIGNAL, s.hint)
    }

    @Test
    fun `held and a lost manual line still win over no signal`() {
        val r = TachoStateReducer()
        val settings = TachoSettings(request = LineRequest(1, 300.0))
        r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, settings)
        repeat(LineFollower.LOST_UPDATES) { r.reduce(frame(line(105.0, 30.0)), running, settings) }
        val s = r.reduce(silentFrame(), running, settings)
        assertEquals(TachoStatus.LOST, s.status)
        assertEquals(TachoHint.LOST, s.hint)
        assertEquals(TachoStatus.HELD, TachoUiState(held = true, frame = silentFrame()).status)
    }

    @Test
    fun `a dropped source clears the reading but keeps the manual choice`() {
        val r = TachoStateReducer()
        val settings = TachoSettings(request = LineRequest(1, 300.0))
        val ready = r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, settings)
        assertEquals(300.0, ready.picked!!.frequencyHz, 0.0)
        val dropped = r.reduce(null, running, settings)
        assertNull(dropped.frame)
        assertNull(dropped.picked)
        assertTrue(dropped.manual)
        assertFalse(dropped.lost)
        // 数据回来后接着跟手动选的那条
        val back = r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, settings)
        assertTrue(back.manual)
        assertEquals(300.0, back.picked!!.frequencyHz, 0.0)
    }

    @Test
    fun `a manual line is followed again after holding and releasing`() {
        val r = TachoStateReducer()
        val settings = TachoSettings(request = LineRequest(1, 300.0))
        r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, settings)
        val held = settings.copy(held = true)
        r.reduce(frame(line(105.0, 30.0), line(300.0, 15.0)), running, held)
        val during = r.reduce(frame(line(105.0, 30.0), line(301.0, 15.0)), running, held)
        assertEquals(300.0, during.picked!!.frequencyHz, 0.0)
        val released = r.reduce(frame(line(105.0, 30.0), line(301.5, 15.0)), running, settings)
        assertTrue(released.manual)
        assertEquals(301.5, released.picked!!.frequencyHz, 0.0)
    }

    @Test
    fun `hold needs a reading unless it is already held`() {
        val r = TachoStateReducer()
        assertFalse(r.reduce(frame(ready = false), running, TachoSettings()).canToggleHold)
        assertFalse(r.reduce(silentFrame(), running, TachoSettings()).canToggleHold)
        assertFalse(r.reduce(frame(), running, TachoSettings()).canToggleHold)
        assertTrue(r.reduce(frame(line(105.0, 30.0)), running, TachoSettings()).canToggleHold)
        // 已锁定时总能松开
        assertTrue(TachoUiState(held = true).canToggleHold)
    }
}
