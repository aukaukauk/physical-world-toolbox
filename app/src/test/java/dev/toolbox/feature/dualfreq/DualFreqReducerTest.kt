package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.RawConstellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 页面状态的转换：开始、重放、不支持、单频、没有载波相位、开始 / 取消 / 中途停掉实验、重新开始。 */
class DualFreqReducerTest {

    private val t0 = 500L * Fx.SECOND
    private val scene = ShiftScene(ShiftScene.SEVEN, doubleArrayOf(0.05, 0.02, 0.0))

    private fun at(seconds: Double) = t0 + (seconds * 1e9).toLong()

    /** 开始接收，并送一份卫星方向。 */
    private fun started(): DualFreqReducer = DualFreqReducer().apply {
        handle(DualFreqEvent.Started(t0))
        handle(DualFreqEvent.Satellites(Fx.satellites(t0, scene.sats)))
    }

    /** 场景里的单频观测量（每颗星一条 L1，载波相位有效）。t 是场景时间。 */
    private fun DualFreqReducer.sceneEpoch(nanos: Long, t: Double) =
        handle(DualFreqEvent.Measurement(Fx.snapshot(nanos, scene.observations(t))))

    /** 一颗 L1 + L5 的双频星。 */
    private fun dualObservations(i: Int) = listOf(
        Fx.obs(RawConstellation.GPS, 12, Fx.L1_HZ, adr = 100.0 + i, pr = 2.0e7),
        Fx.obs(RawConstellation.GPS, 12, Fx.L5_HZ, adr = 98.0 + i, pr = 2.0e7 + 4.0),
    )

    @Test
    fun `nothing is taken before the session starts`() {
        val r = DualFreqReducer()
        r.handle(DualFreqEvent.Measurement(Fx.snapshot(t0, dualObservations(0))))
        val s = r.state(gnssPresent = true)
        assertFalse(s.receiving)
        assertNull(s.rawStatus)
        assertEquals(0, s.iono.dualCount)
    }

    @Test
    fun `a replayed snapshot from before the start is ignored`() {
        val r = started()
        r.handle(DualFreqEvent.Measurement(Fx.snapshot(t0 - Fx.SECOND, dualObservations(0))))
        assertNull(r.state(true).rawStatus)
        r.handle(DualFreqEvent.Measurement(Fx.snapshot(t0 + Fx.SECOND, dualObservations(1))))
        val s = r.state(true)
        assertEquals(GnssRawStatus.RUNNING, s.rawStatus)
        assertEquals(1, s.iono.dualCount)
    }

    @Test
    fun `raw measurements not supported until an epoch shows up`() {
        val r = started()
        r.handle(DualFreqEvent.Measurement(Fx.status(t0, GnssRawStatus.NOT_SUPPORTED)))
        assertTrue(r.state(true).rawUnsupported)
        r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(1.0), dualObservations(1))))
        assertFalse(r.state(true).rawUnsupported)
    }

    @Test
    fun `a status replayed from before the start still says raw measurements are not supported`() {
        val r = started()
        r.handle(DualFreqEvent.Measurement(Fx.status(t0 - 10 * Fx.SECOND, GnssRawStatus.NOT_SUPPORTED)))
        assertEquals(GnssRawStatus.NOT_SUPPORTED, r.state(true).rawStatus)
        assertTrue(r.state(true).rawUnsupported)
    }

    @Test
    fun `an older status does not override a newer one`() {
        val r = started()
        r.handle(DualFreqEvent.Measurement(Fx.status(at(1.0), GnssRawStatus.STARTING)))
        r.handle(DualFreqEvent.Measurement(Fx.status(t0 - Fx.SECOND, GnssRawStatus.NOT_SUPPORTED)))
        assertEquals(GnssRawStatus.STARTING, r.state(true).rawStatus)
        assertFalse(r.state(true).rawUnsupported)
    }

    @Test
    fun `empty epochs while the chip warms up do not start the 15 seconds`() {
        val r = started()
        for (s in 0..20) r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(s.toDouble()), emptyList())))
        r.state(true).let {
            assertTrue("收到过 RUNNING 的历元", it.everRunning)
            assertFalse(it.singleFrequency)
            assertFalse(it.noPhase)
        }
        // 只看到三颗也还不算
        for (s in 21..40) {
            r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(s.toDouble()), scene.observations(s.toDouble()).take(3))))
        }
        assertFalse(r.state(true).singleFrequency)
        // 看到足够多的卫星以后再满 15 秒才下结论
        for (s in 41..55) r.sceneEpoch(at(s.toDouble()), s.toDouble())
        assertFalse(r.state(true).singleFrequency)
        r.sceneEpoch(at(56.0), 56.0)
        assertTrue(r.state(true).singleFrequency)
    }

    @Test
    fun `without carrier phase the ionosphere tab shows the pseudorange estimate instead of waiting`() {
        val r = started()
        for (s in 0..15) {
            val t = s.toDouble()
            val observations = scene.observations(t, state = { 0 }) +
                Fx.obs(RawConstellation.GPS, 12, Fx.L5_HZ, adr = 0.0, pr = 2.1e7 + 4.0, adrState = 0)
            r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(t), observations)))
        }
        val s = r.state(true)
        assertTrue(s.noPhase)
        assertNull("没有载波相位就没有参考星", s.iono.reference)
        assertEquals(PanelBody.IONO_NO_PHASE, bodyOf(s))
        assertEquals(DualFreqMath.l1DelayMeters(4.0), l1DelayMeters(s)!!, 1e-6)
    }

    @Test
    fun `a second band without usable carrier phase shows the pseudorange estimate instead of waiting`() {
        val r = started()
        for (s in 0..20) {
            val t = s.toDouble()
            // L1 的载波相位能用，L5 的一直不能用：配得出双频对，相位差却总是没有
            val observations = scene.observations(t) +
                Fx.obs(RawConstellation.GPS, 12, Fx.L5_HZ, adr = 0.0, pr = 2.1e7 + 4.0, adrState = 0)
            r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(t), observations)))
        }
        val s = r.state(true)
        assertFalse(s.noPhase)
        assertFalse(s.singleFrequency)
        assertTrue(s.codeOnly)
        assertNull(s.iono.reference)
        assertEquals(PanelBody.IONO_NO_PHASE, bodyOf(s))
        assertEquals(DualFreqMath.l1DelayMeters(4.0), l1DelayMeters(s)!!, 1e-6)
        // 位移实验只用 L1 的载波相位，照常能做
        assertEquals(PanelBody.SHIFT_IDLE, bodyOf(s.copy(tab = DualFreqTab.SHIFT)))
    }

    @Test
    fun `two bands that never form an l1 and l5 pair still count as single frequency`() {
        val r = started()
        for (s in 0..15) {
            val t = s.toDouble()
            // 同一颗北斗星报 B1C 和 B1I：两个频点，但不是 L1 档加 L5 档，配不成对
            val observations = scene.observations(t) +
                Fx.obs(RawConstellation.BEIDOU, 23, 1_561.098e6, adr = 50.0, pr = 2.1e7 + 1.0)
            r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(t), observations)))
        }
        val s = r.state(true)
        assertTrue(s.singleFrequency)
        assertFalse(s.codeOnly)
        assertEquals(PanelBody.IONO_SINGLE, bodyOf(s))
    }

    @Test
    fun `single frequency is reported after 15 seconds without a second band`() {
        val r = started()
        for (s in 0..14) r.sceneEpoch(at(s.toDouble()), s.toDouble())
        assertFalse("不到 15 秒不下结论", r.state(true).singleFrequency)
        r.sceneEpoch(at(15.0), 15.0)
        val s = r.state(true)
        assertTrue(s.singleFrequency)
        assertFalse("单频也有载波相位", s.noPhase)
    }

    @Test
    fun `a dual frequency epoch anywhere keeps the single frequency flag off`() {
        val r = started()
        r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(0.0), dualObservations(0))))
        for (s in 1..20) r.sceneEpoch(at(s.toDouble()), s.toDouble())
        assertFalse(r.state(true).singleFrequency)
    }

    @Test
    fun `no carrier phase is reported after 15 seconds of invalid phases`() {
        val r = started()
        for (s in 0..15) {
            r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(s.toDouble()), scene.observations(s.toDouble(), state = { 0 }))))
        }
        val s = r.state(true)
        assertTrue(s.noPhase)
        assertFalse(s.canStartShift)
    }

    @Test
    fun `the start button waits for five continuous satellites`() {
        val r = started()
        r.sceneEpoch(at(0.0), -20.0)
        r.sceneEpoch(at(1.0), -19.0)
        assertFalse(r.state(true).canStartShift)
        r.handle(DualFreqEvent.StartShift(at(1.5)))
        assertEquals("条件不够时不理会", ShiftStep.IDLE, r.state(true).shift.step)
        r.sceneEpoch(at(2.0), -18.0)
        assertEquals(7, r.state(true).shift.continuous)
        assertTrue(r.state(true).canStartShift)
    }

    @Test
    fun `phase continuity expires even while the source stays silent`() {
        val r = started()
        for (s in 0..2) r.sceneEpoch(at(s.toDouble()), -25.0 + s)
        r.handle(DualFreqEvent.Tick(at(5.0)))
        assertEquals(7, r.state(true).shift.continuous)
        r.handle(DualFreqEvent.Tick(at(5.0) + 1))
        assertEquals(0, r.state(true).shift.continuous)
        assertFalse(r.state(true).canStartShift)
        for (s in 9..11) {
            r.sceneEpoch(at(s.toDouble()), -25.0 + s)
            assertEquals(s == 11, r.state(true).canStartShift)
        }
        // 最后一次刷新还有效，点击时已过期，也不能开始。
        r.handle(DualFreqEvent.StartShift(at(14.0) + 1))
        assertEquals(ShiftStep.IDLE, r.state(true).shift.step)
    }

    @Test
    fun `a current source interruption resets readiness while stale status cannot`() {
        val r = started()
        for (s in 0..2) r.sceneEpoch(at(s.toDouble()), -25.0 + s)
        fun denied(seconds: Double) = r.handle(
            DualFreqEvent.Measurement(Fx.status(at(seconds), GnssRawStatus.NOT_ALLOWED)),
        )
        denied(1.5)
        assertTrue(r.state(true).canStartShift)
        denied(2.1)
        assertFalse(r.state(true).canStartShift)
        r.sceneEpoch(at(3.0), -22.0)
        assertEquals(0, r.state(true).shift.continuous)
        r.sceneEpoch(at(4.0), -21.0)
        r.sceneEpoch(at(5.0), -20.0)
        assertEquals(7, r.state(true).shift.continuous)
        r.handle(DualFreqEvent.Stopped(at(5.1)))
        assertEquals(0, r.state(true).shift.continuous)
    }

    @Test
    fun `a full experiment through the reducer gives a result`() {
        val r = started()
        // 先攒三个历元，载波相位连续
        for (s in 0..2) r.sceneEpoch(at(s.toDouble()), -25.0 + s)
        val begin = at(3.0)
        r.handle(DualFreqEvent.StartShift(begin))
        assertTrue(r.state(true).measuring)
        for (s in 0..34) {
            val nanos = begin + s * Fx.SECOND
            r.handle(DualFreqEvent.Tick(nanos))
            r.sceneEpoch(nanos, s - 20.0)
            if (s == 22) assertEquals(ShiftStep.MOVING, r.state(true).shift.step)
        }
        val s = r.state(true)
        assertEquals(ShiftStep.RESULT, s.shift.step)
        val result = s.shift.outcome as ShiftOutcome.Success
        assertEquals(0.05, result.eastMeters, 1e-6)
        assertEquals(0.02, result.northMeters, 1e-6)
        assertFalse(s.measuring)
    }

    @Test
    fun `cancel and stopping mid way both drop the experiment`() {
        val r = started()
        for (s in 0..2) r.sceneEpoch(at(s.toDouble()), -25.0 + s)
        r.handle(DualFreqEvent.StartShift(at(3.0)))
        r.handle(DualFreqEvent.CancelShift)
        assertEquals(ShiftStep.IDLE, r.state(true).shift.step)

        r.handle(DualFreqEvent.StartShift(at(3.5)))
        assertTrue(r.state(true).measuring)
        // 权限被收回、页面退到后台
        r.handle(DualFreqEvent.Stopped(at(5.0)))
        val s = r.state(true)
        assertFalse(s.receiving)
        assertFalse(s.measuring)
        assertEquals(ShiftStep.IDLE, s.shift.step)
        assertFalse(s.canStartShift)
    }

    @Test
    fun `the experiment times out into a failure when the chip goes quiet`() {
        val r = started()
        for (s in 0..2) r.sceneEpoch(at(s.toDouble()), -25.0 + s)
        r.handle(DualFreqEvent.StartShift(at(3.0)))
        for (s in 4..40) r.handle(DualFreqEvent.Tick(at(s.toDouble())))
        val s = r.state(true)
        assertEquals(ShiftStep.FAILED, s.shift.step)
        assertEquals(ShiftFailure.TooFewEpochs, (s.shift.outcome as ShiftOutcome.Failed).reason)
    }

    @Test
    fun `starting a new session forgets the old one`() {
        val r = started()
        r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(1.0), dualObservations(1))))
        r.handle(DualFreqEvent.Stopped(at(2.0)))
        r.handle(DualFreqEvent.Started(at(3.0)))
        val s = r.state(true)
        assertTrue(s.receiving)
        assertNull(s.rawStatus)
        assertFalse(s.everRunning)
        assertEquals(0, s.iono.dualCount)
    }

    @Test
    fun `reset clears the ionosphere arcs`() {
        val r = started()
        for (i in 0..5) r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(i.toDouble()), dualObservations(i))))
        assertEquals(1, r.state(true).iono.rows.size)
        r.handle(DualFreqEvent.ResetIono)
        assertTrue(r.state(true).iono.rows.isEmpty())
        r.handle(DualFreqEvent.Measurement(Fx.snapshot(at(6.0), dualObservations(6))))
        assertEquals(0, r.state(true).iono.rows.single().slips)
    }

    @Test
    fun `satellite directions older than the session are not used`() {
        val r = DualFreqReducer()
        r.handle(DualFreqEvent.Started(t0))
        r.handle(DualFreqEvent.Satellites(Fx.satellites(t0 - Fx.SECOND, scene.sats)))
        for (s in 0..3) r.sceneEpoch(at(s.toDouble()), s.toDouble())
        assertEquals(0, r.state(true).shift.continuous)
    }
}
