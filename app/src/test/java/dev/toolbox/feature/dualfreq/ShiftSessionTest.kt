package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.RawConstellation
import dev.toolbox.core.source.gnss.RawState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class ShiftSessionTest {

    private val start = 1_000L * Fx.SECOND
    private val d = doubleArrayOf(0.08, -0.03, 0.0)
    private val scene = ShiftScene(ShiftScene.SEVEN, d)
    private val picker = PhasePicker()

    /** 开始后第 [seconds] 秒的那个历元。 */
    private fun feed(session: ShiftSession, seconds: Double, directions: Map<Int, SatDirection> = scene.directions) {
        val t = seconds - PhaseShift.STILL_BEFORE_SECONDS
        val nanos = start + (seconds * 1e9).toLong()
        session.epoch(nanos, 0, picker.pick(scene.observations(t)), directions)
    }

    @Test
    fun `steps and countdown follow the clock`() {
        val session = ShiftSession()
        assertEquals(ShiftStep.IDLE, session.step(start))
        session.start(start)
        assertEquals(ShiftStep.STILL_BEFORE, session.step(start))
        assertEquals(20, session.secondsLeft(start))
        assertEquals(1, session.secondsLeft(start + 19_200_000_000L))
        assertEquals(ShiftStep.MOVING, session.step(start + 20 * Fx.SECOND))
        assertEquals(4, session.secondsLeft(start + 20 * Fx.SECOND))
        assertEquals(ShiftStep.STILL_AFTER, session.step(start + 24 * Fx.SECOND))
        assertEquals(10, session.secondsLeft(start + 24 * Fx.SECOND))
        assertEquals(0, session.secondsLeft(start + 35 * Fx.SECOND))
    }

    @Test
    fun `a full run solves the displacement when an epoch past the end arrives`() {
        val session = ShiftSession()
        session.start(start)
        for (s in 0..33) feed(session, s.toDouble())
        assertTrue(session.running)
        feed(session, 34.0)
        assertFalse(session.running)
        assertEquals(ShiftStep.RESULT, session.step(start + 35 * Fx.SECOND))
        val result = session.outcome as ShiftOutcome.Success
        assertEquals(0.08, result.eastMeters, 1e-6)
        assertEquals(-0.03, result.northMeters, 1e-6)
        assertEquals(sqrt(0.0073), result.horizontalMeters, 1e-6)
    }

    @Test
    fun `epochs replayed from before the start are ignored`() {
        val session = ShiftSession()
        session.start(start)
        // 一条早于开始的旧值，载波相位是乱的；不该进拟合
        session.epoch(start - Fx.SECOND, 0, scene.sats.associate { it.key to PhaseObs(1.0, true) }, scene.directions)
        for (s in 0..34) feed(session, s.toDouble())
        assertTrue(session.outcome.toString(), session.outcome is ShiftOutcome.Success)
    }

    @Test
    fun `directions are taken when the move starts`() {
        val session = ShiftSession()
        session.start(start)
        for (s in 0..34) {
            // 平移开始以后方向全换成乱的：结果仍按开始平移那一刻的方向算
            val dirs = if (s <= 20) scene.directions else scene.directions.mapValues { SatDirection(10.0, 10.0) }
            feed(session, s.toDouble(), dirs)
        }
        val result = session.outcome as ShiftOutcome.Success
        assertEquals(0.08, result.eastMeters, 1e-6)
    }

    @Test
    fun `cancel goes back to idle`() {
        val session = ShiftSession()
        session.start(start)
        for (s in 0..10) feed(session, s.toDouble())
        session.cancel()
        assertFalse(session.running)
        assertNull(session.outcome)
        assertEquals(ShiftStep.IDLE, session.step(start + 11 * Fx.SECOND))
    }

    @Test
    fun `no epochs at all fails after the grace period`() {
        val session = ShiftSession()
        session.start(start)
        session.tick(start + 34 * Fx.SECOND, scene.directions)
        assertTrue("宽限期内还在等", session.running)
        session.tick(start + 34 * Fx.SECOND + ShiftSession.FINISH_GRACE_NANOS, scene.directions)
        assertEquals(ShiftOutcome.Failed(ShiftFailure.TooFewEpochs), session.outcome)
        assertEquals(ShiftStep.FAILED, session.step(start + 40 * Fx.SECOND))
    }

    @Test
    fun `starting again clears the last result`() {
        val session = ShiftSession()
        session.start(start)
        session.tick(start + 40 * Fx.SECOND, scene.directions)
        session.start(start + 50 * Fx.SECOND)
        assertNull(session.outcome)
        assertEquals(ShiftStep.STILL_BEFORE, session.step(start + 50 * Fx.SECOND))
    }

    @Test
    fun `picker prefers L1 and keeps to the same code`() {
        val p = PhasePicker()
        val key = satelliteKey(RawConstellation.GPS, 3)
        val first = p.pick(
            listOf(
                Fx.obs(RawConstellation.GPS, 3, Fx.L5_HZ, adr = 5.0, cn0 = 45.0),
                Fx.obs(RawConstellation.GPS, 3, Fx.L1_HZ, adr = 1.0, cn0 = 30.0, codeType = "C"),
            ),
        )
        assertEquals(1.0, first.getValue(key).adrMeters, 0.0)
        val second = p.pick(
            listOf(
                Fx.obs(RawConstellation.GPS, 3, Fx.L1_HZ, adr = 9.0, cn0 = 48.0, codeType = "X"),
                Fx.obs(RawConstellation.GPS, 3, Fx.L1_HZ, adr = 2.0, cn0 = 31.0, codeType = "C"),
            ),
        )
        assertEquals(2.0, second.getValue(key).adrMeters, 0.0)
        // 选定的那一路没有了：这颗星这一历元缺席
        assertTrue(p.pick(listOf(Fx.obs(RawConstellation.GPS, 3, Fx.L5_HZ, adr = 5.0))).isEmpty())
    }

    @Test
    fun `picker does not swap in the other code when the chosen one is missing`() {
        val p = PhasePicker()
        val key = satelliteKey(RawConstellation.GALILEO, 11)
        val first = p.pick(
            listOf(
                Fx.obs(RawConstellation.GALILEO, 11, Fx.L1_HZ, adr = 1.0, cn0 = 45.0, codeType = "B"),
                Fx.obs(RawConstellation.GALILEO, 11, Fx.L1_HZ, adr = 1.0476, cn0 = 40.0, codeType = "C"),
            ),
        )
        assertEquals(1.0, first.getValue(key).adrMeters, 0.0)
        // B 这一路缺了一个历元：同频段的 C 不能顶上
        val missing = p.pick(listOf(Fx.obs(RawConstellation.GALILEO, 11, Fx.L1_HZ, adr = 1.0476, codeType = "C")))
        assertFalse(key in missing)
    }

    @Test
    fun `a satellite whose chosen code drops for one epoch is left out of the experiment`() {
        val session = ShiftSession()
        val dropped = ShiftScene.SEVEN[3].key
        session.start(start)
        for (s in 0..34) {
            val t = s - PhaseShift.STILL_BEFORE_SECONDS.toDouble()
            val observations = scene.observations(t).map {
                // 这一历元只剩另一种码，ADR 差四分之一周
                if (s == 27 && satelliteKey(it.constellationType, it.svid) == dropped) {
                    it.copy(codeType = "X", adrMeters = it.adrMeters + 0.0476)
                } else {
                    it
                }
            }
            session.epoch(start + s * Fx.SECOND, 0, picker.pick(observations), scene.directions)
        }
        val result = session.outcome as ShiftOutcome.Success
        assertEquals(6, result.satellites)
        assertTrue(result.rows.none { it.key == dropped })
        assertEquals(0.08, result.eastMeters, 1e-6)
        assertEquals(-0.03, result.northMeters, 1e-6)
    }

    @Test
    fun `a clock reference that is never set breaks neither the count nor the solve`() {
        val c = PhaseContinuity()
        repeat(3) { i -> c.update(i * Fx.SECOND, null, scene.sats.associate { it.key to PhaseObs(1.0, true) }) }
        assertEquals(7, c.count(scene.directions))
        val outcome = PhaseShift.solve(scene.epochs().map { it.copy(clockSerial = null) }, scene.directions)
        assertTrue(outcome.toString(), outcome is ShiftOutcome.Success)
        assertEquals(7, (outcome as ShiftOutcome.Success).satellites)
    }

    @Test
    fun `a clock reference appearing or dropping out for a moment does not break continuity`() {
        val c = PhaseContinuity()
        val phases = scene.sats.associate { it.key to PhaseObs(1.0, true) }
        repeat(3) { i -> c.update(i * Fx.SECOND, null, phases) }
        // 芯片定了时：null → 0
        c.update(3 * Fx.SECOND, 0, phases)
        assertEquals(7, c.count(scene.directions))
        // 一个历元暂时没有，又回来
        c.update(4 * Fx.SECOND, null, phases)
        c.update(5 * Fx.SECOND, 0, phases)
        assertEquals(7, c.count(scene.directions))
        // 0 → null → 1：钟换过了，从头数
        c.update(6 * Fx.SECOND, null, phases)
        c.update(7 * Fx.SECOND, 1, phases)
        assertEquals(0, c.count(scene.directions))
    }

    @Test
    fun `continuity counts satellites with three usable epochs and a known direction`() {
        val c = PhaseContinuity()
        val dirs = scene.directions - ShiftScene.SEVEN[0].key
        fun update(i: Int, serial: Int = 0, broken: Int? = null) = c.update(
            i * Fx.SECOND,
            serial,
            scene.sats.associate { it.key to PhaseObs(1.0, it.key != broken) },
        )
        update(0)
        update(1)
        assertEquals(0, c.count(dirs))
        update(2)
        assertEquals("七颗里一颗不知道方向", 6, c.count(dirs))
        update(3, broken = ShiftScene.SEVEN[1].key)
        assertEquals(5, c.count(dirs))
        update(4, serial = 1)
        assertEquals("钟重启以后从头数", 0, c.count(dirs))
    }

    @Test
    fun `an unusable state is not continuous`() {
        val c = PhaseContinuity()
        val key = satelliteKey(RawConstellation.GPS, 3)
        repeat(5) { i -> c.update(i * Fx.SECOND, 0, mapOf(key to PhaseObs(1.0, false))) }
        assertEquals(0, c.count(mapOf(key to SatDirection(30.0, 0.0))))
        assertFalse(hasUsablePhase(Fx.obs(1, 3, Fx.L1_HZ, adr = 1.0, adrState = RawState.ADR_VALID or RawState.ADR_RESET)))
    }

    @Test
    fun `picker waits for a usable phase before settling on a signal`() {
        val p = PhasePicker()
        val key = satelliteKey(RawConstellation.GPS, 3)
        val reset = RawState.ADR_VALID or RawState.ADR_RESET
        // 头一个历元只有 L5，相位还没锁好
        assertFalse(p.pick(listOf(Fx.obs(RawConstellation.GPS, 3, Fx.L5_HZ, adr = 5.0, adrState = reset))).getValue(key).usable)
        // L1 一直锁不好时用能用的 L5，之后 L1 好了也不换
        val l1 = Fx.obs(RawConstellation.GPS, 3, Fx.L1_HZ, adr = 1.0, adrState = reset)
        val l5 = Fx.obs(RawConstellation.GPS, 3, Fx.L5_HZ, adr = 6.0)
        assertEquals(PhaseObs(6.0, true), p.pick(listOf(l1, l5)).getValue(key))
        assertEquals(PhaseObs(6.0, true), p.pick(listOf(Fx.obs(RawConstellation.GPS, 3, Fx.L1_HZ, adr = 1.0), l5)).getValue(key))
    }
}
