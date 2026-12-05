package dev.toolbox.feature.doppler

import dev.toolbox.R
import dev.toolbox.core.audio.OutputRoute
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
    fun `without a speaker the emit tab is disabled`() {
        assertEquals(setOf(DopplerMode.EMIT.ordinal), DopplerUiState(hasSpeaker = false).disabledModes)
        assertEquals(emptySet<Int>(), DopplerUiState(hasSpeaker = true).disabledModes)
    }

    @Test
    fun `the external output warning is only for the emitter`() {
        assertTrue(emitting().copy(route = OutputRoute.BLUETOOTH).warnExternal)
        assertFalse(emitting().copy(route = OutputRoute.SPEAKER).warnExternal)
        assertFalse(DopplerUiState(route = OutputRoute.WIRED).warnExternal)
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
}
