package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.RawConstellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.abs

/** 读数区的种类、状态标签、重来提示、台阶卡的行、「L1 多走的路」那一格：页签 × 步骤 × 各种标志。 */
class DualFreqPanelsTest {

    private fun row(svid: Int, elevation: Double?, codeMeters: Double = 4.0) = TecRow(
        constellationType = RawConstellation.GPS,
        svid = svid,
        lowBand = "L1",
        highBand = "L5",
        elevationDeg = elevation,
        codeTecu = DualFreqMath.tecu(codeMeters),
        deltaTecu = null,
        alignedTecu = null,
        noiseTecu = null,
        arcSeconds = 0,
        slips = 0,
    )

    private val running = DualFreqUiState(receiving = true, rawStatus = GnssRawStatus.RUNNING, everRunning = true)
    private val withReference = running.copy(
        iono = TecSnapshot(dualCount = 1, reference = TecReference(row(12, 60.0), 5.0), rows = listOf(row(12, 60.0)), rowTotal = 1),
    )

    private fun shift(state: DualFreqUiState, step: ShiftStep, continuous: Int = 7, outcome: ShiftOutcome? = null) =
        state.copy(tab = DualFreqTab.SHIFT, shift = ShiftView(step = step, continuous = continuous, outcome = outcome))

    private val failed = ShiftOutcome.Failed(ShiftFailure.NotEnoughSatellites(3))

    @Test
    fun `ionosphere tab body and chip`() {
        val starting = DualFreqUiState(receiving = true)
        assertEquals(PanelBody.IONO_WAIT, bodyOf(starting))
        assertEquals(PanelChip.STARTING, chipOf(starting))

        assertEquals(PanelBody.IONO_WAIT, bodyOf(running))
        assertEquals(PanelChip.WAITING, chipOf(running))

        assertEquals(PanelBody.IONO_READING, bodyOf(withReference))
        assertEquals(PanelChip.TRACKING, chipOf(withReference))

        val single = running.copy(singleFrequency = true, noPhase = true)
        assertEquals("单频优先", PanelBody.IONO_SINGLE, bodyOf(single))
        assertEquals(PanelChip.UNSUPPORTED, chipOf(single))

        val noPhase = running.copy(noPhase = true)
        assertEquals(PanelBody.IONO_NO_PHASE, bodyOf(noPhase))
        assertEquals(PanelChip.CODE_ONLY, chipOf(noPhase))
    }

    @Test
    fun `shift tab body and chip`() {
        assertEquals(PanelBody.SHIFT_IDLE, bodyOf(shift(running, ShiftStep.IDLE)))
        assertEquals(PanelChip.READY, chipOf(shift(running, ShiftStep.IDLE)))

        for (step in listOf(ShiftStep.STILL_BEFORE, ShiftStep.MOVING, ShiftStep.STILL_AFTER)) {
            assertEquals(PanelBody.SHIFT_COUNTDOWN, bodyOf(shift(running, step)))
            assertEquals(PanelChip.MEASURING, chipOf(shift(running, step)))
        }

        val result = shift(running, ShiftStep.RESULT, outcome = ShiftOutcome.Success(0.1, 0.0, 0.0, 0.001, 7, 1012, emptyList()))
        assertEquals(PanelBody.SHIFT_RESULT, bodyOf(result))
        assertEquals(PanelChip.RESULT, chipOf(result))

        val noPhase = running.copy(noPhase = true)
        assertEquals(PanelBody.SHIFT_NO_PHASE, bodyOf(shift(noPhase, ShiftStep.IDLE)))
        assertEquals(PanelChip.UNSUPPORTED, chipOf(shift(noPhase, ShiftStep.IDLE)))

        // 没测成以后才发现不给载波相位：仍显示没测成，提示换成原因
        val failedNoPhase = shift(noPhase, ShiftStep.FAILED, continuous = 0, outcome = failed)
        assertEquals(PanelBody.SHIFT_FAILED, bodyOf(failedNoPhase))
        assertEquals(PanelChip.FAILED, chipOf(failedNoPhase))
        assertEquals(RetryHint.NO_PHASE, retryHintOf(failedNoPhase))
    }

    @Test
    fun `retry hint says why the start button is grey`() {
        assertEquals(RetryHint.FEW_SATELLITES, retryHintOf(shift(running, ShiftStep.FAILED, continuous = 4, outcome = failed)))
        assertEquals(RetryHint.RETRY, retryHintOf(shift(running, ShiftStep.FAILED, continuous = 5, outcome = failed)))
        assertEquals(RetryHint.FEW_SATELLITES, retryHintOf(shift(running, ShiftStep.RESULT, continuous = 0)))
    }

    @Test
    fun `step rows are capped with the worst first`() {
        val rows = (1..20).map { StepRow(1000 + it, 0.0, it * 0.001 * if (it % 2 == 0) 1 else -1) }
        val shown = visibleSteps(rows)
        assertEquals(MAX_STEP_ROWS, shown.size)
        assertEquals(1020, shown.first().key)
        assertEquals((20 downTo 9).map { 1000 + it }, shown.map { it.key })
        val small = rows.take(3)
        assertEquals(small.sortedByDescending { abs(it.differenceMeters) }, visibleSteps(small))
    }

    @Test
    fun `L1 delay card falls back to the pseudorange only without carrier phase`() {
        assertEquals(5.0, l1DelayMeters(withReference)!!, 0.0)
        val rows = TecSnapshot(dualCount = 2, rows = listOf(row(3, null, 9.0), row(5, 40.0, 4.0)), rowTotal = 2)
        assertNull("还在等载波相位时不给", l1DelayMeters(running.copy(iono = rows)))
        val noPhase = running.copy(noPhase = true, iono = rows)
        assertEquals("跳过不知道仰角的", 5, codeOnlyReference(noPhase.iono)?.svid)
        assertEquals(DualFreqMath.l1DelayMeters(4.0), l1DelayMeters(noPhase)!!, 1e-9)
        assertNull(l1DelayMeters(running.copy(noPhase = true)))
    }
}
