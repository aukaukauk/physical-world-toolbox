package dev.toolbox.feature.doppler

import dev.toolbox.R
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.source.audio.MicFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DopplerUiStateTest {

    private val nearUltrasoundLines = setOf(
        R.string.doppler_mic_declared,
        R.string.doppler_mic_undeclared,
        R.string.doppler_speaker_declared,
        R.string.doppler_speaker_undeclared,
    )

    private fun listening(phase: DopplerPhase, carrier: Int = 1, block: DopplerReadout.() -> DopplerReadout = { this }) =
        DopplerUiState(
            settings = DopplerSettings(carrierIndex = carrier),
            listen = DopplerListen(listening = true, readout = DopplerReadout(phase = phase).block()),
        )

    private fun emitting(carrier: Int = 1) =
        DopplerUiState(settings = DopplerSettings(mode = DopplerMode.EMIT, carrierIndex = carrier), emitting = true)

    private fun DopplerNote.lines(): List<Int> = listOf(title.res) + details.map { it.res }

    @Test
    fun `labels and notes for every phase`() {
        val idle = DopplerUiState()
        assertEquals(DopplerPhase.IDLE, idle.phase)
        assertEquals(R.string.doppler_status_idle, idle.statusLabel)
        assertEquals(NoteKind.IDLE_LISTEN, idle.note.kind)
        assertEquals(R.string.doppler_hint_idle_listen, idle.note.title.res)

        val idleEmit = DopplerUiState(settings = DopplerSettings(mode = DopplerMode.EMIT))
        assertEquals(R.string.doppler_status_idle, idleEmit.statusLabel)
        assertEquals(R.string.doppler_hint_idle_emit, idleEmit.note.title.res)

        val searching = listening(DopplerPhase.SEARCHING)
        assertEquals(R.string.doppler_status_searching, searching.statusLabel)
        assertEquals(NoteLine(R.string.doppler_searching, NoteArg.CARRIER), searching.note.title)

        val zeroing = listening(DopplerPhase.ZEROING)
        assertEquals(R.string.doppler_status_zeroing, zeroing.statusLabel)
        assertEquals(listOf(R.string.doppler_zeroing, R.string.doppler_zeroing_hint), zeroing.note.lines())

        val tracking = listening(DopplerPhase.TRACKING)
        assertEquals(R.string.doppler_status_tracking, tracking.statusLabel)
        assertEquals(R.string.doppler_tracking, tracking.note.title.res)
        assertEquals(listOf(NoteLine(R.string.doppler_tracking_shift, NoteArg.SHIFT)), tracking.note.details)

        val lost = listening(DopplerPhase.LOST)
        assertEquals(R.string.doppler_status_lost, lost.statusLabel)
        assertEquals(listOf(R.string.doppler_lost), lost.note.lines())

        val emit = emitting()
        assertEquals(DopplerPhase.EMITTING, emit.phase)
        assertEquals(R.string.doppler_status_emitting, emit.statusLabel)
        assertEquals(NoteLine(R.string.doppler_emitting, NoteArg.CARRIER), emit.note.title)
    }

    @Test
    fun `listening before the first frame counts as searching`() {
        val s = DopplerUiState(listen = DopplerListen(listening = true))
        assertEquals(DopplerPhase.SEARCHING, s.phase)
    }

    @Test
    fun `after stopping with a reading the label says stopped and the reading stays`() {
        val s = DopplerUiState(listen = DopplerListen(listening = false, readout = DopplerReadout(DopplerPhase.TRACKING, velocity = 0.42)))
        assertEquals(DopplerPhase.IDLE, s.phase)
        assertEquals(R.string.doppler_status_stopped, s.statusLabel)
        assertEquals("+0.42", s.heroValue)
        assertNull("停下后不显示电平", s.levelText)
    }

    @Test
    fun `hero shows the carrier in kilohertz when emitting`() {
        assertEquals("20", emitting(carrier = 2).heroValue)
        assertNull(DopplerUiState().heroValue)
        val withReading = DopplerUiState(
            settings = DopplerSettings(mode = DopplerMode.EMIT),
            listen = DopplerListen(readout = DopplerReadout(DopplerPhase.TRACKING, velocity = 1.0, maxApproach = 1.2, level = 0.1)),
        )
        assertNull("当声源时三格都没有", withReading.maxApproachText)
        assertNull(withReading.maxRecedeText)
        assertNull(withReading.levelText)
    }

    @Test
    fun `reading cards show the fastest values and the level while listening`() {
        val s = listening(DopplerPhase.TRACKING) { copy(maxApproach = 1.234, maxRecede = -0.5, level = 0.0282) }
        assertEquals("+1.23", s.maxApproachText)
        assertEquals("−0.50", s.maxRecedeText)
        assertEquals("−31", s.levelText)
    }

    @Test
    fun `a microphone failure only takes over the panel on the listen tab`() {
        val failed = DopplerUiState(listen = DopplerListen(failure = MicFailure.OPEN_FAILED))
        assertEquals(MicFailure.OPEN_FAILED, failed.micFailure)
        // 切到「当声源」：读数区回来，可以发声
        val emit = failed.copy(settings = failed.settings.copy(mode = DopplerMode.EMIT))
        assertNull(emit.micFailure)
        assertEquals(R.string.doppler_status_idle, emit.statusLabel)
        assertEquals(NoteKind.IDLE_EMIT, emit.note.kind)
    }

    @Test
    fun `rezero only while listening`() {
        assertFalse(DopplerUiState().canRezero)
        assertTrue(listening(DopplerPhase.ZEROING).canRezero)
        assertFalse(emitting().canRezero)
    }

    @Test
    fun `without a speaker the reflect and emit tabs are disabled`() {
        assertEquals(setOf(1, 2), DopplerUiState(hasSpeaker = false).disabledModes)
        assertEquals(setOf(DopplerMode.REFLECT.ordinal, DopplerMode.EMIT.ordinal), DopplerUiState(hasSpeaker = false).disabledModes)
        assertEquals(emptySet<Int>(), DopplerUiState(hasSpeaker = true).disabledModes)
    }

    @Test
    fun `the external output warning is only for the emitter`() {
        assertTrue(emitting().copy(route = OutputRoute.BLUETOOTH).warnExternal)
        assertFalse(emitting().copy(route = OutputRoute.SPEAKER).warnExternal)
        assertFalse(DopplerUiState(route = OutputRoute.WIRED).warnExternal)
        // 单机：声音走耳机时本机麦克风听不到
        assertTrue(DopplerUiState(settings = DopplerSettings(mode = DopplerMode.REFLECT), route = OutputRoute.WIRED).warnExternal)
    }

    @Test
    fun `running covers both listening and emitting, haptics are quiet only while listening`() {
        assertFalse(DopplerUiState().running)
        assertTrue(listening(DopplerPhase.SEARCHING).running)
        assertTrue(listening(DopplerPhase.SEARCHING).measuring)
        assertTrue(emitting().running)
        assertFalse(emitting().measuring)
    }

    @Test
    fun `digital silence while searching uses the no-signal note`() {
        assertEquals(NoteKind.NO_SIGNAL, listening(DopplerPhase.SEARCHING) { copy(noSignal = true) }.note.kind)
        // 别的阶段不受影响
        assertEquals(NoteKind.TRACKING, listening(DopplerPhase.TRACKING) { copy(noSignal = true) }.note.kind)
    }

    @Test
    fun `zeroing for more than three seconds changes the detail`() {
        val slow = listening(DopplerPhase.ZEROING) { copy(zeroingSlow = true) }
        assertEquals(NoteKind.ZEROING_SLOW, slow.note.kind)
        assertEquals(listOf(R.string.doppler_zeroing, R.string.doppler_zeroing_slow), slow.note.lines())
    }

    @Test
    fun `clipping only shows while listening`() {
        assertTrue(listening(DopplerPhase.TRACKING) { copy(clipping = true) }.clipping)
        val stopped = DopplerUiState(listen = DopplerListen(readout = DopplerReadout(DopplerPhase.TRACKING, clipping = true)))
        assertFalse(stopped.clipping)
    }

    @Test
    fun `the near-ultrasound sentence appears only on 18 and 20 kHz and only while searching or emitting`() {
        // 6 kHz：哪里都没有
        DopplerPhase.entries.filter { it != DopplerPhase.IDLE && it != DopplerPhase.EMITTING }.forEach { phase ->
            assertTrue(listening(phase, carrier = 0).note.lines().none { it in nearUltrasoundLines })
        }
        assertTrue(emitting(carrier = 0).note.lines().none { it in nearUltrasoundLines })

        for (carrier in listOf(1, 2)) {
            val searching = listening(carrier = carrier, phase = DopplerPhase.SEARCHING).note.lines()
            assertTrue(R.string.doppler_searching_high in searching)
            assertTrue(R.string.doppler_mic_undeclared in searching)
            assertTrue(R.string.doppler_mic_declared in listening(carrier = carrier, phase = DopplerPhase.SEARCHING).copy(micNearUltrasound = true).note.lines())

            assertEquals(listOf(R.string.doppler_emitting, R.string.doppler_speaker_undeclared), emitting(carrier).note.lines())
            assertTrue(R.string.doppler_speaker_declared in emitting(carrier).copy(speakerNearUltrasound = true).note.lines())

            listOf(DopplerPhase.ZEROING, DopplerPhase.TRACKING, DopplerPhase.LOST).forEach { phase ->
                assertTrue(listening(phase, carrier = carrier).note.lines().none { it in nearUltrasoundLines })
            }
            assertTrue(DopplerUiState(settings = DopplerSettings(carrierIndex = carrier)).note.lines().none { it in nearUltrasoundLines })
        }
    }

    // ── 单机 ──

    private fun reflecting(phase: DopplerPhase, carrier: Int = 1, block: DopplerReadout.() -> DopplerReadout = { this }) =
        DopplerUiState(
            settings = DopplerSettings(mode = DopplerMode.REFLECT, carrierIndex = carrier),
            listen = DopplerListen(listening = true, readout = DopplerReadout(phase = phase).block(), mode = DopplerMode.REFLECT),
            // 单机时扬声器在放载波
            emitting = true,
        )

    @Test
    fun `reflect labels and notes for every phase`() {
        val idle = DopplerUiState(settings = DopplerSettings(mode = DopplerMode.REFLECT))
        assertEquals(R.string.doppler_status_idle, idle.statusLabel)
        assertEquals(listOf(R.string.doppler_hint_idle_reflect), idle.note.lines())

        val selfTest = reflecting(DopplerPhase.SEARCHING)
        assertEquals("单机放着载波也不算「发声中」", DopplerPhase.SEARCHING, selfTest.phase)
        assertEquals(R.string.doppler_status_self_test, selfTest.statusLabel)
        assertEquals(NoteKind.SELF_TEST, selfTest.note.kind)
        assertEquals(NoteLine(R.string.doppler_self_test, NoteArg.CARRIER), selfTest.note.title)

        val weak = reflecting(DopplerPhase.WEAK)
        assertEquals(R.string.doppler_status_weak, weak.statusLabel)
        assertEquals(NoteLine(R.string.doppler_weak, NoteArg.CARRIER), weak.note.title)
        assertEquals(R.string.doppler_weak_hint, weak.note.details.first().res)

        val zeroing = reflecting(DopplerPhase.ZEROING)
        assertEquals(R.string.doppler_status_zeroing, zeroing.statusLabel)
        assertEquals(listOf(R.string.doppler_reflect_zeroing), zeroing.note.lines())
        val slow = reflecting(DopplerPhase.ZEROING) { copy(zeroingSlow = true) }
        assertEquals(listOf(R.string.doppler_reflect_zeroing, R.string.doppler_reflect_zeroing_slow), slow.note.lines())

        val tracking = reflecting(DopplerPhase.TRACKING) { copy(direction = GestureDirection.STILL, velocity = 0.0) }
        assertEquals(NoteKind.REFLECT_TRACKING, tracking.note.kind)
        assertEquals(listOf(R.string.doppler_reflect_tracking, R.string.doppler_reflect_tracking_hint), tracking.note.lines())
        assertEquals("没在动显示 0.00", "0.00", tracking.heroValue)
    }

    @Test
    fun `while tracking the reflect label follows the hand`() {
        val labels = mapOf(
            GestureDirection.APPROACH to R.string.doppler_status_approach,
            GestureDirection.RECEDE to R.string.doppler_status_recede,
            GestureDirection.MOVING to R.string.doppler_status_moving,
            GestureDirection.STILL to R.string.doppler_status_still,
        )
        labels.forEach { (direction, label) ->
            val s = reflecting(DopplerPhase.TRACKING) { copy(direction = direction) }
            assertEquals(label, s.statusLabel)
            // 动向变了说明不跟着换
            assertEquals(NoteKind.REFLECT_TRACKING, s.note.kind)
        }
        assertEquals(R.string.doppler_status_still, reflecting(DopplerPhase.TRACKING).statusLabel)
        // 双机测速中仍是「测速中」
        assertEquals(R.string.doppler_status_tracking, listening(DopplerPhase.TRACKING) { copy(direction = GestureDirection.APPROACH) }.statusLabel)
    }

    @Test
    fun `reflect shows clipping in the note and the chip`() {
        val clipped = reflecting(DopplerPhase.TRACKING) { copy(clipping = true) }
        assertTrue(clipped.clipping)
        assertEquals(NoteKind.CLIPPED, clipped.note.kind)
        assertEquals(listOf(R.string.doppler_clipped), clipped.note.lines())
        // 双机只亮标签，说明不换
        assertEquals(NoteKind.TRACKING, listening(DopplerPhase.TRACKING) { copy(clipping = true) }.note.kind)
    }

    @Test
    fun `a stopped reflect run keeps the last speed and goes back to the idle note`() {
        // 发声自己停了（拔耳机）：测量跟着停，扬声器也不放了，读数留着单机那一份
        val stopped = DopplerUiState(
            settings = DopplerSettings(mode = DopplerMode.REFLECT),
            listen = DopplerListen(
                listening = false,
                readout = DopplerReadout(
                    phase = DopplerPhase.TRACKING,
                    velocity = 0.5,
                    level = 0.02,
                    clipping = true,
                    direction = GestureDirection.APPROACH,
                ),
                mode = DopplerMode.REFLECT,
            ),
            stopReason = StopReason.BECOMING_NOISY,
        )
        assertEquals(DopplerPhase.IDLE, stopped.phase)
        assertEquals(R.string.doppler_status_stopped, stopped.statusLabel)
        assertEquals("大读数停在最后的值", "+0.50", stopped.heroValue)
        assertNull("载波电平只在听的时候有", stopped.levelText)
        assertFalse("停下后不再亮削波", stopped.clipping)
        assertEquals(NoteKind.IDLE_REFLECT, stopped.note.kind)
        assertEquals(listOf(R.string.doppler_hint_idle_reflect), stopped.note.lines())
        assertFalse(stopped.emitToggle)
        assertFalse(stopped.canRezero)
        assertFalse(stopped.running)
    }

    @Test
    fun `digital silence in reflect uses the no-signal note instead of saying weak`() {
        assertEquals(NoteKind.NO_SIGNAL, reflecting(DopplerPhase.WEAK) { copy(noSignal = true) }.note.kind)
        assertEquals(NoteKind.NO_SIGNAL, reflecting(DopplerPhase.SEARCHING) { copy(noSignal = true) }.note.kind)
        assertEquals(NoteKind.REFLECT_TRACKING, reflecting(DopplerPhase.TRACKING) { copy(noSignal = true) }.note.kind)
    }

    @Test
    fun `the weak note carries both near-ultrasound sentences only on 18 and 20 kHz`() {
        for (carrier in listOf(1, 2)) {
            val lines = reflecting(DopplerPhase.WEAK, carrier).note.lines()
            assertTrue(R.string.doppler_speaker_undeclared in lines)
            assertTrue(R.string.doppler_mic_undeclared in lines)
            val declared = reflecting(DopplerPhase.WEAK, carrier).copy(speakerNearUltrasound = true, micNearUltrasound = true).note.lines()
            assertTrue(R.string.doppler_speaker_declared in declared)
            assertTrue(R.string.doppler_mic_declared in declared)
            // 别的阶段都没有
            listOf(DopplerPhase.SEARCHING, DopplerPhase.ZEROING, DopplerPhase.TRACKING).forEach { phase ->
                assertTrue(reflecting(phase, carrier).note.lines().none { it in nearUltrasoundLines })
            }
        }
        val low = reflecting(DopplerPhase.WEAK, carrier = 0).note.lines()
        assertTrue(low.none { it in nearUltrasoundLines })
        assertEquals(listOf(R.string.doppler_weak, R.string.doppler_weak_hint_low), low)
    }

    @Test
    fun `reflect reading cards, rezero and haptics`() {
        val s = reflecting(DopplerPhase.TRACKING) { copy(maxApproach = 0.503, maxRecede = -0.447, level = 0.02, velocity = 0.503) }
        assertEquals("+0.50", s.maxApproachText)
        assertEquals("−0.45", s.maxRecedeText)
        assertEquals("−34", s.levelText)
        assertEquals("+0.50", s.heroValue)
        assertTrue(s.canRezero)
        assertTrue("单机在听：不出触感", s.measuring)
        assertFalse("单机放载波不给开关触感", s.emitToggle)
        assertTrue(emitting().emitToggle)
        assertTrue(s.running)
    }

    @Test
    fun `a reading from the other listening tab is not shown`() {
        val listenReading = DopplerListen(readout = DopplerReadout(DopplerPhase.TRACKING, velocity = 1.2, maxApproach = 1.5))
        val onReflect = DopplerUiState(settings = DopplerSettings(mode = DopplerMode.REFLECT), listen = listenReading)
        assertNull(onReflect.heroValue)
        assertNull(onReflect.maxApproachText)
        assertEquals(R.string.doppler_status_idle, onReflect.statusLabel)
        // 回到双机，读数还在
        val back = onReflect.copy(settings = DopplerSettings(mode = DopplerMode.LISTEN))
        assertEquals("+1.20", back.heroValue)
        assertEquals(R.string.doppler_status_stopped, back.statusLabel)
    }

    @Test
    fun `the curve shows only on the tab that measured it`() {
        val onListen = DopplerUiState(listen = DopplerListen(readout = DopplerReadout(DopplerPhase.TRACKING, velocity = 1.2)))
        assertTrue(onListen.measuredHere)
        assertEquals(R.string.doppler_trend_empty, onListen.trendEmptyText)
        // 双机测完切到单机：和读数一样不显示双机的曲线
        val onReflect = onListen.copy(settings = DopplerSettings(mode = DopplerMode.REFLECT))
        assertFalse(onReflect.measuredHere)
        assertEquals(R.string.doppler_trend_empty, onReflect.trendEmptyText)
        // 当声源不测速：不显示听的曲线，空着时也不叫人点开始测速
        val onEmit = onListen.copy(settings = DopplerSettings(mode = DopplerMode.EMIT), emitting = true)
        assertFalse(onEmit.measuredHere)
        assertEquals(R.string.doppler_trend_empty_emit, onEmit.trendEmptyText)
        // 单机测的曲线回到单机还在，到双机不显示
        val reflected = DopplerUiState(
            settings = DopplerSettings(mode = DopplerMode.REFLECT),
            listen = DopplerListen(mode = DopplerMode.REFLECT),
        )
        assertTrue(reflected.measuredHere)
        assertFalse(reflected.copy(settings = DopplerSettings(mode = DopplerMode.LISTEN)).measuredHere)
    }

    @Test
    fun `a microphone failure takes over the panel on the reflect tab too`() {
        val failed = DopplerUiState(
            settings = DopplerSettings(mode = DopplerMode.REFLECT),
            listen = DopplerListen(failure = MicFailure.OPEN_FAILED, mode = DopplerMode.REFLECT),
        )
        assertEquals(MicFailure.OPEN_FAILED, failed.micFailure)
    }
}
