package dev.toolbox.feature.carperf

import dev.toolbox.ui.haptics.HapticKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPerfUiStateTest {

    @Test
    fun `panel shows unsupported, then the prompt, then readings`() {
        assertEquals(CarPerfPanelKind.UNSUPPORTED, CarPerfUiState(gnssPresent = false).panelKind(true))
        assertEquals(CarPerfPanelKind.UNSUPPORTED, CarPerfUiState(accelPresent = false).panelKind(true))
        assertEquals(CarPerfPanelKind.PROMPT, CarPerfUiState().panelKind(false))
        assertEquals(CarPerfPanelKind.READING, CarPerfUiState().panelKind(true))
    }

    @Test
    fun `the primary button needs permission to start but can always stop`() {
        assertFalse(CarPerfUiState().canToggle(false))
        assertTrue(CarPerfUiState().canToggle(true))
        val armed = CarPerfUiState(perf = PerfSnapshot(phase = PerfPhase.ACCEL_TIMING))
        assertTrue(armed.armed)
        assertTrue(armed.canToggle(false))
        assertFalse(CarPerfUiState(accelPresent = false).canToggle(true))
    }

    @Test
    fun `other modes are disabled only while armed`() {
        assertEquals(emptySet<PerfMode>(), CarPerfUiState(perf = PerfSnapshot(phase = PerfPhase.RESULT)).disabledModes)
        assertEquals(
            setOf(PerfMode.ACCEL, PerfMode.BRAKE),
            CarPerfUiState(perf = PerfSnapshot(mode = PerfMode.CORNER, phase = PerfPhase.CORNERING)).disabledModes,
        )
    }

    @Test
    fun `quality flag comes from the current mode's result only when showing it`() {
        val accel = AccelResult(t60 = 4.0, quality = FixQuality.POOR)
        assertEquals(FixQuality.POOR, CarPerfUiState(perf = PerfSnapshot(phase = PerfPhase.RESULT, accel = accel)).resultQuality)
        assertNull(CarPerfUiState(perf = PerfSnapshot(phase = PerfPhase.IDLE, accel = accel)).resultQuality)
        assertNull(
            CarPerfUiState(perf = PerfSnapshot(mode = PerfMode.BRAKE, phase = PerfPhase.RESULT, accel = accel)).resultQuality,
        )
    }

    @Test
    fun `haptics confirm automatic results and reject voids`() {
        assertEquals(HapticKind.CONFIRM, outcomeHaptic(PerfPhase.ACCEL_TIMING, PerfPhase.RESULT))
        assertEquals(HapticKind.CONFIRM, outcomeHaptic(PerfPhase.BRAKING, PerfPhase.RESULT))
        assertEquals("一两秒就刹停时，判出刹车的那次定位已经停了", HapticKind.CONFIRM, outcomeHaptic(PerfPhase.BRAKE_READY, PerfPhase.RESULT))
        assertNull("过弯是点停止出的结果", outcomeHaptic(PerfPhase.CORNERING, PerfPhase.RESULT))
        assertEquals(HapticKind.REJECT, outcomeHaptic(PerfPhase.ACCEL_READY, PerfPhase.VOID))
        assertEquals(HapticKind.REJECT, outcomeHaptic(PerfPhase.BRAKING, PerfPhase.VOID))
        assertNull(outcomeHaptic(PerfPhase.VOID, PerfPhase.VOID))
        assertNull(outcomeHaptic(PerfPhase.IDLE, PerfPhase.WAIT_FIX))
    }
}
