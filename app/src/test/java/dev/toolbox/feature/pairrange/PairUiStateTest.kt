package dev.toolbox.feature.pairrange

import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.sonar.SonarMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairUiStateTest {

    private val three = listOf(0.0114, 0.0113, 0.0115)

    private fun running(readout: PairReadout?, zeroX: Double? = null) =
        PairUiState(measure = PairMeasure(running = true, readout = readout, zeroX = zeroX))

    private fun stopped(readout: PairReadout?, zeroX: Double? = null) =
        PairUiState(measure = PairMeasure(running = false, readout = readout, zeroX = zeroX))

    @Test
    fun `not started is ready`() {
        assertEquals(PairStatus.READY, PairUiState().status)
        assertFalse(PairUiState().running)
    }

    @Test
    fun `just started without a frame yet is starting`() {
        assertEquals(PairStatus.STARTING, running(null).status)
    }

    @Test
    fun `each phase maps to its status while running`() {
        val expected = mapOf(
            PairPhase.BOOT to PairStatus.STARTING,
            PairPhase.NOT_HEARD to PairStatus.NOT_HEARD,
            PairPhase.SEARCHING to PairStatus.SEARCHING,
            PairPhase.RANGING to PairStatus.RANGING,
            PairPhase.LOST to PairStatus.LOST,
        )
        PairPhase.entries.forEach { assertEquals(it.name, expected.getValue(it), running(PairReadout(phase = it)).status) }
    }

    @Test
    fun `after stopping the last reading stays as the last result`() {
        val s = stopped(PairReadout(phase = PairPhase.RANGING, recent = three))
        assertEquals(PairStatus.LAST, s.status)
        assertEquals(SonarMath.speedOfSound(20.0) / 2 * 0.0114, s.distance!!, 1e-9)
    }

    @Test
    fun `after stopping without enough measurements it is ready again`() {
        assertEquals(PairStatus.READY, stopped(PairReadout(phase = PairPhase.SEARCHING, recent = three.take(2))).status)
        assertEquals(PairStatus.READY, stopped(PairReadout(phase = PairPhase.NOT_HEARD)).status)
    }

    @Test
    fun `too slow only while searching or lost with three late replies`() {
        assertTrue(running(PairReadout(phase = PairPhase.SEARCHING, lateStreak = 3)).tooSlow)
        assertTrue(running(PairReadout(phase = PairPhase.LOST, lateStreak = 4)).tooSlow)
        assertFalse(running(PairReadout(phase = PairPhase.LOST, lateStreak = 2)).tooSlow)
        assertFalse(running(PairReadout(phase = PairPhase.RANGING, lateStreak = 3)).tooSlow)
        assertFalse(stopped(PairReadout(phase = PairPhase.SEARCHING, lateStreak = 3)).tooSlow)
    }

    @Test
    fun `zero button needs a reading or an existing zero`() {
        assertFalse(PairUiState().canToggleZero)
        assertFalse(running(PairReadout(phase = PairPhase.RANGING, recent = three.take(2))).canToggleZero)
        assertTrue(running(PairReadout(phase = PairPhase.RANGING, recent = three)).canToggleZero)
        assertTrue(stopped(null, zeroX = 0.0003).canToggleZero)
        assertTrue(stopped(null, zeroX = 0.0003).zeroed)
    }

    @Test
    fun `zeroing stores the current median and toggling again clears it`() {
        assertEquals(0.0114, toggledZero(null, three)!!, 0.0)
        assertNull(toggledZero(0.0114, three))
        assertNull(toggledZero(null, three.take(2)))
    }

    @Test
    fun `a zeroed reading subtracts the zero point`() {
        val s = running(PairReadout(phase = PairPhase.RANGING, recent = three), zeroX = 0.0114)
        assertEquals(0.0, s.distance!!, 1e-12)
        assertEquals("0.00", PairMath.formatDistance(s.distance))
    }

    @Test
    fun `reply alarm only shows while running`() {
        val bad = PairReadout(phase = PairPhase.RANGING, recent = three, replyBad = true)
        assertTrue(running(bad).replyBad)
        assertFalse(stopped(bad).replyBad)
    }

    @Test
    fun `temperature changes the speed and has limits`() {
        assertEquals(SonarMath.speedOfSound(-10.0), PairUiState(tempC = -10).speed, 0.0)
        assertFalse(PairUiState(tempC = SonarMath.MIN_TEMP_C).canColder)
        assertFalse(PairUiState(tempC = SonarMath.MAX_TEMP_C).canWarmer)
        assertTrue(PairUiState().canColder && PairUiState().canWarmer)
    }

    @Test
    fun `external output is flagged`() {
        assertTrue(PairUiState(route = OutputRoute.WIRED).externalOutput)
        assertFalse(PairUiState().externalOutput)
    }

    @Test
    fun `output stopping on its own stops a running measurement with the reason`() {
        assertEquals(StopReason.BECOMING_NOISY, outputStopReason(StopReason.BECOMING_NOISY, running = true))
        assertEquals(StopReason.FOCUS_LOST, outputStopReason(StopReason.FOCUS_LOST, running = true))
        assertNull(outputStopReason(StopReason.REQUESTED, running = true))
        assertNull(outputStopReason(StopReason.BECOMING_NOISY, running = false))
        assertNull(outputStopReason(null, running = true))
    }

    @Test
    fun `stopping keeps the reading and the zero, so the last result shows`() {
        val m = PairMeasure(running = true, readout = PairReadout(phase = PairPhase.RANGING, recent = three), zeroX = 0.0003)
        val halted = m.halted()
        assertFalse(halted.running)
        assertEquals(m.readout, halted.readout)
        assertEquals(0.0003, halted.zeroX!!, 0.0)
        assertEquals(PairStatus.LAST, PairUiState(measure = halted).status)
    }

    @Test
    fun `starting again clears the reading, failure and stop reason but keeps the zero`() {
        val m = PairMeasure(
            running = false,
            readout = PairReadout(phase = PairPhase.RANGING, recent = three),
            zeroX = 0.0003,
            failure = MicFailure.STREAM_ERROR,
            stopReason = StopReason.BECOMING_NOISY,
        )
        val started = m.started()
        assertTrue(started.running)
        assertNull(started.readout)
        assertNull(started.failure)
        assertNull(started.stopReason)
        assertEquals(0.0003, started.zeroX!!, 0.0)
        assertEquals(PairStatus.STARTING, PairUiState(measure = started).status)
    }

    @Test
    fun `a frame arriving after the stop does not change the last result`() {
        val last = PairReadout(phase = PairPhase.RANGING, recent = three)
        val late = PairReadout(phase = PairPhase.LOST)
        val stopped = PairMeasure(running = true, readout = last).halted()
        assertEquals(last, stopped.withStep(late).readout)
        assertEquals(late, PairMeasure(running = true, readout = last).withStep(late).readout)
    }

    @Test
    fun `a mic failure or the output stopping on its own halts with the reason and keeps the reading`() {
        val m = PairMeasure(running = true, readout = PairReadout(phase = PairPhase.RANGING, recent = three))
        val failed = m.failed(MicFailure.OPEN_FAILED)
        assertFalse(failed.running)
        assertEquals(MicFailure.OPEN_FAILED, failed.failure)
        assertEquals(m.readout, failed.readout)

        val noisy = m.outputStopped(StopReason.BECOMING_NOISY)
        assertFalse(noisy.running)
        assertEquals(StopReason.BECOMING_NOISY, noisy.stopReason)
        assertEquals(PairStatus.LAST, PairUiState(measure = noisy).status)
    }
}
