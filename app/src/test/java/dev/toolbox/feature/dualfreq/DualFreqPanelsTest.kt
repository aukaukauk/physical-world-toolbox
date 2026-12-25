package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.RawConstellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** 读数区的种类、台阶卡的行、「L1 多走的路」那一格：页签 × 步骤 × 各种标志。 */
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
    fun `ionosphere tab body`() {
        val starting = DualFreqUiState(receiving = true)
        assertEquals(PanelBody.IONO_WAIT, bodyOf(starting))

        assertEquals(PanelBody.IONO_WAIT, bodyOf(running))

        assertEquals(PanelBody.IONO_READING, bodyOf(withReference))

        val single = running.copy(singleFrequency = true, noPhase = true)
        assertEquals("单频优先", PanelBody.IONO_SINGLE, bodyOf(single))

        val noPhase = running.copy(noPhase = true)
        assertEquals(PanelBody.IONO_NO_PHASE, bodyOf(noPhase))
    }

    @Test
    fun `shift tab body`() {
        assertEquals(PanelBody.SHIFT_IDLE, bodyOf(shift(running, ShiftStep.IDLE)))

        for (step in listOf(ShiftStep.STILL_BEFORE, ShiftStep.MOVING, ShiftStep.STILL_AFTER)) {
            assertEquals(PanelBody.SHIFT_COUNTDOWN, bodyOf(shift(running, step)))
        }

        val result = shift(running, ShiftStep.RESULT, outcome = ShiftOutcome.Success(0.1, 0.0, 0.0, 0.001, 7, 1012, emptyList()))
        assertEquals(PanelBody.SHIFT_RESULT, bodyOf(result))

        val noPhase = running.copy(noPhase = true)
        assertEquals(PanelBody.SHIFT_NO_PHASE, bodyOf(shift(noPhase, ShiftStep.IDLE)))

        // 没测成以后才发现不给载波相位：仍显示没测成
        val failedNoPhase = shift(noPhase, ShiftStep.FAILED, continuous = 0, outcome = failed)
        assertEquals(PanelBody.SHIFT_FAILED, bodyOf(failedNoPhase))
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

    @Test
    fun `satellite in the drawing follows the elevation and stays inside`() {
        val diagonal = satelliteSpot(45f, right = 100f, up = 100f)
        assertEquals(100f, diagonal.right, 1e-3f)
        assertEquals(100f, diagonal.up, 1e-3f)

        val overhead = satelliteSpot(90f, right = 180f, up = 140f)
        assertEquals(0f, overhead.right, 1e-3f)
        assertEquals(140f, overhead.up, 1e-3f)

        assertEquals("太低的按最低仰角画", satelliteSpot(MIN_DRAWN_ELEVATION_DEG, 180f, 140f), satelliteSpot(-3f, 180f, 140f))
        for (elevation in 0..90 step 5) {
            val spot = satelliteSpot(elevation.toFloat(), right = 180f, up = 140f)
            assertTrue("$elevation", spot.right in -1e-3f..180.01f && spot.up in 0f..140.01f)
        }
    }

    @Test
    fun `rings are the smallest round size that holds the shift`() {
        assertEquals(1, ringStepCentimeters(0.0))
        assertEquals(1, ringStepCentimeters(2.0))
        assertEquals(2, ringStepCentimeters(2.1))
        assertEquals(5, ringStepCentimeters(9.6))
        assertEquals(10, ringStepCentimeters(10.1))
        assertEquals(20, ringStepCentimeters(33.0))
        assertEquals(100, ringStepCentimeters(150.0))
        assertEquals(5_000, ringStepCentimeters(1e9))
    }

    @Test
    fun `elapsed seconds run through the three steps`() {
        fun at(step: ShiftStep, left: Int) = shiftElapsedSeconds(ShiftView(step = step, secondsLeft = left))
        assertEquals(0, at(ShiftStep.STILL_BEFORE, 20))
        assertEquals(20, at(ShiftStep.STILL_BEFORE, 0))
        assertEquals(20, at(ShiftStep.MOVING, 4))
        assertEquals(23, at(ShiftStep.MOVING, 1))
        assertEquals(24, at(ShiftStep.STILL_AFTER, 10))
        assertEquals(34, at(ShiftStep.STILL_AFTER, 0))
        assertEquals(0, at(ShiftStep.IDLE, 0))
    }

    @Test
    fun `result is only shown after a finished run`() {
        val success = ShiftOutcome.Success(0.1, 0.0, 0.0, 0.001, 7, 1012, emptyList())
        assertEquals(success, resultOf(ShiftView(step = ShiftStep.RESULT, outcome = success)))
        assertNull(resultOf(ShiftView(step = ShiftStep.MOVING, outcome = success)))
        assertNull(resultOf(ShiftView(step = ShiftStep.FAILED, outcome = failed)))
    }
}
