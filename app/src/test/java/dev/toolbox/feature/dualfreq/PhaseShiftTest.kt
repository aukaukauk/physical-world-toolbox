package dev.toolbox.feature.dualfreq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.sqrt

class PhaseShiftTest {

    private val d = doubleArrayOf(0.10, 0.05, 0.0)

    private fun error(outcome: ShiftOutcome, expected: DoubleArray): Double {
        val s = outcome as ShiftOutcome.Success
        val de = s.eastMeters - expected[0]
        val dn = s.northMeters - expected[1]
        val du = s.upMeters - expected[2]
        return sqrt(de * de + dn * dn + du * du)
    }

    @Test
    fun `line of sight points east north and up`() {
        val up = PhaseShift.lineOfSight(SatDirection(90.0, 0.0))
        assertEquals(1.0, up[2], 1e-12)
        val east = PhaseShift.lineOfSight(SatDirection(0.0, 90.0))
        assertEquals(1.0, east[0], 1e-12)
        assertEquals(0.0, east[1], 1e-12)
    }

    @Test
    fun `exact data gives the displacement back`() {
        val scene = ShiftScene(ShiftScene.SEVEN, d)
        val outcome = PhaseShift.solve(scene.epochs(), scene.directions)
        assertTrue(outcome.toString(), outcome is ShiftOutcome.Success)
        outcome as ShiftOutcome.Success
        assertTrue("误差 ${error(outcome, d)}", error(outcome, d) < 1e-6)
        assertTrue(outcome.rmsMeters < 1e-6)
        assertEquals(7, outcome.satellites)
        assertEquals(6, outcome.rows.size)
        // 参考星是仰角最高的 G12
        assertEquals(satelliteKey(1, 12), outcome.referenceKey)
        assertEquals(sqrt(0.0125), outcome.horizontalMeters, 1e-6)
    }

    @Test
    fun `four millimeters of phase noise stays within three centimeters`() {
        val scene = ShiftScene(ShiftScene.SEVEN, d)
        val random = Random(42)
        val outcome = PhaseShift.solve(scene.epochs(noise = { random.nextGaussian() * 0.004 }), scene.directions)
        assertTrue(outcome.toString(), outcome is ShiftOutcome.Success)
        assertTrue("误差 ${error(outcome, d)}", error(outcome, d) < 0.03)
    }

    @Test
    fun `no movement gives zero`() {
        val scene = ShiftScene(ShiftScene.SEVEN, doubleArrayOf(0.0, 0.0, 0.0))
        val outcome = PhaseShift.solve(scene.epochs(), scene.directions)
        assertTrue(error(outcome, doubleArrayOf(0.0, 0.0, 0.0)) < 1e-6)
    }

    @Test
    fun `a satellite with a cycle slip is dropped and the rest still solve`() {
        val scene = ShiftScene(ShiftScene.SEVEN, d)
        val slipped = ShiftScene.SEVEN[3].key
        val outcome = PhaseShift.solve(
            scene.epochs(usable = { sat, t -> !(sat.key == slipped && t == 2.0) }),
            scene.directions,
        )
        assertTrue(outcome.toString(), outcome is ShiftOutcome.Success)
        outcome as ShiftOutcome.Success
        assertEquals(6, outcome.satellites)
        assertTrue(outcome.rows.none { it.key == slipped })
        assertTrue(error(outcome, d) < 1e-6)
    }

    @Test
    fun `only four usable satellites is not enough`() {
        val scene = ShiftScene(ShiftScene.SEVEN, d)
        val kept = ShiftScene.SEVEN.take(4).map { it.key }.toSet()
        val outcome = PhaseShift.solve(scene.epochs(usable = { sat, t -> sat.key in kept || t < -5 }), scene.directions)
        assertEquals(ShiftOutcome.Failed(ShiftFailure.NotEnoughSatellites(4)), outcome)
    }

    @Test
    fun `satellites all in one direction cannot be solved`() {
        val same = ShiftScene.SEVEN.map { it.copy(direction = SatDirection(40.0, 100.0)) }
        val scene = ShiftScene(same, d)
        val outcome = PhaseShift.solve(scene.epochs(), scene.directions)
        assertTrue(outcome.toString(), (outcome as ShiftOutcome.Failed).reason == ShiftFailure.BadGeometry)
    }

    @Test
    fun `a ten centimeter error on one satellite fails the residual check`() {
        val bad = ShiftScene.SEVEN[2].key
        val scene = ShiftScene(ShiftScene.SEVEN, d, stepError = mapOf(bad to 0.10))
        val outcome = PhaseShift.solve(scene.epochs(), scene.directions)
        assertTrue(outcome.toString(), outcome is ShiftOutcome.Failed)
        val reason = (outcome as ShiftOutcome.Failed).reason
        assertTrue(reason.toString(), reason is ShiftFailure.Inconsistent && reason.rmsMeters > PhaseShift.MAX_RMS_METERS)
        // 对不上时也给出各颗星的台阶
        assertEquals(6, outcome.rows.size)
    }

    @Test
    fun `a clock restart voids every satellite`() {
        val scene = ShiftScene(ShiftScene.SEVEN, d)
        val outcome = PhaseShift.solve(scene.epochs(serial = { t -> if (t < 6) 0 else 1 }), scene.directions)
        assertEquals(ShiftOutcome.Failed(ShiftFailure.NotEnoughSatellites(0)), outcome)
    }

    @Test
    fun `a clock reference that appears or drops out for a moment is not a restart`() {
        val scene = ShiftScene(ShiftScene.SEVEN, d)
        // 前 10 个历元芯片还没定时（没有钟基准），之后有了
        val appears = scene.epochs().mapIndexed { i, e -> e.copy(clockSerial = if (i < 10) null else 0) }
        val first = PhaseShift.solve(appears, scene.directions)
        assertTrue(first.toString(), first is ShiftOutcome.Success)
        assertEquals(7, (first as ShiftOutcome.Success).satellites)
        // 中途一个历元暂时没有
        val gap = scene.epochs().mapIndexed { i, e -> e.copy(clockSerial = if (i == 15) null else 0) }
        assertTrue(PhaseShift.solve(gap, scene.directions) is ShiftOutcome.Success)
        // 断一下回来时换了：还是钟重启
        val restarted = scene.epochs().mapIndexed { i, e -> e.copy(clockSerial = if (i < 15) 0 else if (i == 15) null else 1) }
        assertEquals(ShiftOutcome.Failed(ShiftFailure.NotEnoughSatellites(0)), PhaseShift.solve(restarted, scene.directions))
    }

    @Test
    fun `satellites without a direction are not used`() {
        val scene = ShiftScene(ShiftScene.SEVEN, d)
        val directions = scene.directions - ShiftScene.SEVEN[0].key - ShiftScene.SEVEN[1].key - ShiftScene.SEVEN[2].key
        val outcome = PhaseShift.solve(scene.epochs(), directions)
        assertEquals(ShiftOutcome.Failed(ShiftFailure.NotEnoughSatellites(4)), outcome)
    }

    @Test
    fun `too few epochs after the move is reported as such`() {
        val scene = ShiftScene(ShiftScene.SEVEN, d)
        val epochs = scene.epochs().filter { it.tSeconds < 6 }
        assertEquals(ShiftOutcome.Failed(ShiftFailure.TooFewEpochs), PhaseShift.solve(epochs, scene.directions))
    }
}
