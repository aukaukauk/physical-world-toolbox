package dev.toolbox.feature.noiserng

import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseRngReducerTest {

    private fun source(s: NoiseSource, state: EngineSourceState, credited: Long = 0, running: Boolean = true) =
        SourceSnapshot(s, state, running, if (state == EngineSourceState.PREPARING) null else 800, 2.0, credited, null, 0)

    private fun snapshot(
        states: Map<NoiseSource, EngineSourceState>,
        bufferFull: Boolean = false,
        available: Int = 0,
        credited: Map<NoiseSource, Long> = emptyMap(),
    ) = NoiseSnapshot(
        sources = states.mapValues { (s, st) -> source(s, st, credited[s] ?: 0) },
        availableBits = available,
        bufferFull = bufferFull,
        blocks = 0,
        rateBitsPerSecond = null,
        symbols = 0,
        creditedMilli = credited.values.sum(),
        usedBits = 0,
        viewSources = emptyList(),
        bitView = BitView.EMPTY,
    )

    private val micOn = MicControl(present = true, wanted = true, permitted = true, status = MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, ""))
    private val micOff = MicControl(present = true, wanted = false, permitted = false, status = MicStatus.Idle)
    private val listening = NoiseSource.entries.filter { it != NoiseSource.MIC }.associateWith<NoiseSource, SensorStatus> { SensorStatus.Listening }

    private fun reduce(
        snapshot: NoiseSnapshot,
        settings: NoiseSettings = NoiseSettings(),
        draws: DrawState = DrawState.EMPTY,
        mic: MicControl = micOn,
        statuses: Map<NoiseSource, SensorStatus> = listening,
    ) = NoiseRngReducer.reduce(snapshot, settings, draws, mic, statuses, copied = false)

    private fun all(state: EngineSourceState) = NoiseSource.entries.associateWith { state }

    @Test
    fun `overall status priority`() {
        val counting = all(EngineSourceState.COUNTING)
        val failed = counting + (NoiseSource.GYROSCOPE to EngineSourceState.HEALTH_FAILED)
        assertEquals(OverallStatus.HEALTH_FAILED, reduce(snapshot(failed, bufferFull = true)).overall)
        assertEquals(OverallStatus.BUFFER_FULL, reduce(snapshot(counting, bufferFull = true)).overall)
        val some = all(EngineSourceState.LOW_ENTROPY) + (NoiseSource.MIC to EngineSourceState.COUNTING) +
            (NoiseSource.ACCELEROMETER to EngineSourceState.COUNTING)
        val state = reduce(snapshot(some))
        assertEquals(OverallStatus.COUNTING, state.overall)
        assertEquals(2, state.countingSources)
        assertEquals(OverallStatus.PREPARING, reduce(snapshot(all(EngineSourceState.PREPARING))).overall)
        assertEquals(OverallStatus.LOW_ENTROPY, reduce(snapshot(all(EngineSourceState.LOW_ENTROPY))).overall)
        // 气压计只观察：它没通过不算总状态的「检测没通过」
        val baro = all(EngineSourceState.LOW_ENTROPY) + (NoiseSource.BAROMETER to EngineSourceState.HEALTH_FAILED)
        assertEquals(OverallStatus.LOW_ENTROPY, reduce(snapshot(baro)).overall)
        // 麦克风关着、传感器都在准备：仍是「正在准备」
        assertEquals(OverallStatus.PREPARING, reduce(snapshot(all(EngineSourceState.PREPARING)), mic = micOff).overall)
    }

    private fun micRow(state: NoiseRngUiState) = state.rows.first { it.source == NoiseSource.MIC }

    @Test
    fun `microphone row and button`() {
        val snap = snapshot(all(EngineSourceState.COUNTING))
        // 关着、没有权限
        var s = reduce(snap, mic = micOff)
        assertEquals(SourceStatus.OFF, micRow(s).status)
        assertNull(micRow(s).micSource)
        assertEquals(MicButton.USE, NoiseRngReducer.micButton(s.mic, asking = false))
        // 等权限
        assertEquals(MicButton.DONT_USE, NoiseRngReducer.micButton(s.mic, asking = true))
        // 有权限、没开
        val permitted = micOff.copy(permitted = true)
        s = reduce(snap, mic = permitted)
        assertEquals(SourceStatus.OFF, micRow(s).status)
        assertEquals(MicButton.USE, NoiseRngReducer.micButton(permitted, asking = false))
        // 想开、没权限
        assertEquals(SourceStatus.OFF, micRow(reduce(snap, mic = micOff.copy(wanted = true))).status)
        // 在录：未处理音源
        s = reduce(snap, mic = micOn)
        assertEquals(SourceStatus.COUNTING, micRow(s).status)
        assertEquals(MicAudioSource.UNPROCESSED, micRow(s).micSource)
        assertEquals(MicButton.STOP, NoiseRngReducer.micButton(micOn, asking = false))
        // 在录：语音识别音源
        val voice = micOn.copy(status = MicStatus.Running(MicAudioSource.VOICE_RECOGNITION, 48_000, ""))
        assertEquals(MicAudioSource.VOICE_RECOGNITION, micRow(reduce(snap, mic = voice)).micSource)
        // 打不开
        val failed = micOn.copy(status = MicStatus.Failed(MicFailure.OPEN_FAILED))
        assertEquals(SourceStatus.UNAVAILABLE, micRow(reduce(snap, mic = failed)).status)
        assertEquals(MicButton.RETRY, NoiseRngReducer.micButton(failed, asking = false))
        // 本机没有麦克风
        val none = MicControl(present = false, wanted = false, permitted = false, status = MicStatus.Idle)
        val absent = reduce(snapshot(all(EngineSourceState.COUNTING) - NoiseSource.MIC), mic = none)
        assertEquals(SourceStatus.ABSENT, micRow(absent).status)
        assertNull(NoiseRngReducer.micButton(none, asking = false))
        assertTrue(absent.supported)
    }

    @Test
    fun `sensor rows merge hardware and system status`() {
        val snap = snapshot(all(EngineSourceState.COUNTING) - NoiseSource.BAROMETER)
        val statuses = listening - NoiseSource.BAROMETER +
            (NoiseSource.GYROSCOPE to SensorStatus.Unavailable(SensorUnavailable.REGISTER_FAILED))
        val rows = reduce(snap, statuses = statuses).rows.associateBy { it.source }
        assertEquals(SourceStatus.ABSENT, rows.getValue(NoiseSource.BAROMETER).status)
        assertEquals(SourceStatus.UNAVAILABLE, rows.getValue(NoiseSource.GYROSCOPE).status)
        assertEquals(SourceStatus.COUNTING, rows.getValue(NoiseSource.ACCELEROMETER).status)
        // 重新开始后还没收到数据：正在准备
        val idle = snapshot(all(EngineSourceState.COUNTING)).let { s ->
            NoiseSnapshot(
                s.sources.mapValues { (k, v) -> source(k, v.state, running = false) },
                0, false, 0, null, 0, 0, 0, emptyList(), BitView.EMPTY,
            )
        }
        assertTrue(reduce(idle).rows.all { it.status == SourceStatus.PREPARING })
    }

    @Test
    fun `only the barometer is not supported`() {
        val none = MicControl(present = false, wanted = false, permitted = false, status = MicStatus.Idle)
        val s = reduce(snapshot(mapOf(NoiseSource.BAROMETER to EngineSourceState.PREPARING)), mic = none)
        assertFalse(s.supported)
        assertFalse(s.primaryEnabled)
    }

    @Test
    fun `contribution shares add up`() {
        val credited = mapOf(NoiseSource.MIC to 3_000_000L, NoiseSource.ACCELEROMETER to 1_000_000L)
        val s = reduce(snapshot(all(EngineSourceState.COUNTING), credited = credited))
        val rows = s.rows.associateBy { it.source }
        assertEquals(0.75f, rows.getValue(NoiseSource.MIC).share, 1e-6f)
        assertEquals(0.25f, rows.getValue(NoiseSource.ACCELEROMETER).share, 1e-6f)
        assertEquals(3000L, rows.getValue(NoiseSource.MIC).creditedBits)
        assertEquals(4000L, s.chain.creditedBits)
    }

    @Test
    fun `invalid input disables the primary button`() {
        val snap = snapshot(all(EngineSourceState.COUNTING))
        assertTrue(reduce(snap).primaryEnabled)
        val badRange = NoiseSettings(mode = NoiseMode.INTEGER, minText = "10", maxText = "5")
        val s = reduce(snap, settings = badRange)
        assertFalse(s.primaryEnabled)
        assertEquals(RangeInput.Invalid(RangeError.MIN_GREATER), s.range)
        assertFalse(reduce(snap, settings = NoiseSettings(mode = NoiseMode.PICK, listText = " \n ")).primaryEnabled)
        assertTrue(reduce(snap, settings = NoiseSettings(mode = NoiseMode.PICK, listText = "甲\n乙")).primaryEnabled)
        assertNull(NoiseRngReducer.request(badRange))
        assertEquals(DrawRequest.Integer(1, 100), NoiseRngReducer.request(NoiseSettings(mode = NoiseMode.INTEGER)))
        assertEquals(DrawRequest.Dice(6, 1), NoiseRngReducer.request(NoiseSettings(mode = NoiseMode.DICE)))
        assertEquals(DrawRequest.Hex(32), NoiseRngReducer.request(NoiseSettings(mode = NoiseMode.HEX)))
        assertEquals(DrawRequest.Coin, NoiseRngReducer.request(NoiseSettings()))
    }

    @Test
    fun `waiting turns the primary button into cancel`() {
        val snap = snapshot(all(EngineSourceState.LOW_ENTROPY))
        val waiting = DrawState(emptyList(), DrawRequest.Coin, 1)
        val bad = NoiseSettings(mode = NoiseMode.INTEGER, minText = "x")
        val s = reduce(snap, settings = bad, draws = waiting)
        assertTrue(s.pending)
        assertTrue(s.primaryEnabled)
        assertEquals(PanelHint.Pending(1), s.hint)
        assertEquals(1, s.shortfall)
    }

    @Test
    fun `panel hint`() {
        // 麦克风开着、安静时也「熵不够」：不再叫人打开麦克风
        assertEquals(PanelHint.Starved(suggestMic = false), reduce(snapshot(all(EngineSourceState.LOW_ENTROPY))).hint)
        assertEquals(PanelHint.Idle, reduce(snapshot(all(EngineSourceState.LOW_ENTROPY), available = 8)).hint)
        assertEquals(PanelHint.Idle, reduce(snapshot(all(EngineSourceState.PREPARING))).hint)
        val coin = DrawResult(4, DrawRequest.Coin, listOf(1L), 3, 2)
        val s = reduce(snapshot(all(EngineSourceState.COUNTING)), draws = DrawState(listOf(coin), null, 0))
        assertEquals(PanelHint.Last(4, 3, 2), s.hint)
        assertEquals(coin, s.result)
    }

    @Test
    fun `the starved hint suggests the microphone only when it would help`() {
        val low = snapshot(all(EngineSourceState.LOW_ENTROPY))
        // 关着：没有权限、有权限没开、点了还在等权限都一样，打开麦克风有用
        assertEquals(PanelHint.Starved(suggestMic = true), reduce(low, mic = micOff).hint)
        assertEquals(PanelHint.Starved(suggestMic = true), reduce(low, mic = micOff.copy(permitted = true)).hint)
        assertEquals(PanelHint.Starved(suggestMic = true), reduce(low, mic = micOff.copy(wanted = true)).hint)
        // 开着（在录、打不开）
        assertEquals(PanelHint.Starved(suggestMic = false), reduce(low, mic = micOn).hint)
        val failed = micOn.copy(status = MicStatus.Failed(MicFailure.OPEN_FAILED))
        assertEquals(PanelHint.Starved(suggestMic = false), reduce(low, mic = failed).hint)
        // 本机没有麦克风
        val none = MicControl(present = false, wanted = false, permitted = false, status = MicStatus.Idle)
        val noMic = snapshot(all(EngineSourceState.LOW_ENTROPY) - NoiseSource.MIC)
        assertEquals(PanelHint.Starved(suggestMic = false), reduce(noMic, mic = none).hint)
        // 传感器都读数不变（包括计入中停住的）也算没有源在计入
        assertEquals(PanelHint.Starved(suggestMic = true), reduce(snapshot(all(EngineSourceState.FROZEN)), mic = micOff).hint)
    }

    @Test
    fun `result follows the selected mode`() {
        val dice = DrawResult(2, DrawRequest.Dice(6, 2), listOf(3L, 4L), 6, 0)
        val coin = DrawResult(1, DrawRequest.Coin, listOf(0L), 1, 0)
        val draws = DrawState(listOf(dice, coin), null, 0)
        val snap = snapshot(all(EngineSourceState.COUNTING))
        assertEquals(coin, reduce(snap, settings = NoiseSettings(mode = NoiseMode.COIN), draws = draws).result)
        assertEquals(dice, reduce(snap, settings = NoiseSettings(mode = NoiseMode.DICE), draws = draws).result)
        assertNull(reduce(snap, settings = NoiseSettings(mode = NoiseMode.HEX), draws = draws).result)
        assertEquals(2, reduce(snap, draws = draws).history.size)
    }

    @Test
    fun `only integers, hex and picks can be copied`() {
        val snap = snapshot(all(EngineSourceState.COUNTING))
        fun copy(mode: NoiseMode, result: DrawResult) =
            reduce(snap, settings = NoiseSettings(mode = mode), draws = DrawState(listOf(result), null, 0))
        assertNull(copy(NoiseMode.COIN, DrawResult(1, DrawRequest.Coin, listOf(1L), 1, 0)).copyText)
        assertNull(copy(NoiseMode.DICE, DrawResult(1, DrawRequest.Dice(6, 1), listOf(5L), 3, 0)).copyText)
        val integer = copy(NoiseMode.INTEGER, DrawResult(1, DrawRequest.Integer(-50, 50), listOf(-17L), 7, 0))
        assertEquals("-17", integer.copyText)
        assertFalse(integer.copySensitive)
        val hex = copy(NoiseMode.HEX, DrawResult(1, DrawRequest.Hex(16), List(16) { 0xABL }, 128, 0))
        assertEquals("ab".repeat(16), hex.copyText)
        assertTrue(hex.copySensitive)
        val pick = copy(NoiseMode.PICK, DrawResult(1, DrawRequest.Pick(listOf("甲", "乙", "丙")), listOf(2L), 2, 0))
        assertEquals("丙", pick.copyText)
        assertFalse(pick.copySensitive)
    }

    @Test
    fun `view falls back to a running source`() {
        val ring = BitRing().apply { repeat(300) { add(it % 2) } }
        val snap = snapshot(all(EngineSourceState.COUNTING)).let { s ->
            NoiseSnapshot(
                s.sources, 0, false, 0, null, 0, 0, 0,
                viewSources = listOf(NoiseSource.ACCELEROMETER, NoiseSource.GYROSCOPE),
                bitView = ring.view(),
            )
        }
        val s = reduce(snap, settings = NoiseSettings(view = BitViewKind.RAW, viewSource = NoiseSource.MIC))
        assertEquals(listOf(NoiseSource.ACCELEROMETER, NoiseSource.GYROSCOPE), s.viewSources)
        assertEquals(NoiseSource.ACCELEROMETER, s.viewSource)
        // 位图是引擎按同一个选择算好的（选哪个环见 NoiseEngineTest），这里原样带过去
        assertEquals(256, s.bitView.mapBits)
        val g = reduce(snap, settings = NoiseSettings(view = BitViewKind.RAW, viewSource = NoiseSource.GYROSCOPE))
        assertEquals(NoiseSource.GYROSCOPE, g.viewSource)
        assertTrue(reduce(snapshot(all(EngineSourceState.COUNTING))).let { it.viewSources.isEmpty() && it.viewSource == null })
    }
}
