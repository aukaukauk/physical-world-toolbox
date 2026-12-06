package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.RawConstellation
import dev.toolbox.core.source.gnss.RawState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class TecTrackerTest {

    private val g05 = satelliteKey(RawConstellation.GPS, 5)
    private val g12 = satelliteKey(RawConstellation.GPS, 12)
    private val high = mapOf(g05 to SatDirection(60.0, 90.0))

    private fun pair(svid: Int, code: Double, phase: Double?) =
        FreqPair(RawConstellation.GPS, svid, "L1", "L5", code, phase)

    private fun epoch(i: Int, vararg pairs: FreqPair, serial: Int = 0) =
        TecEpoch(i * Fx.SECOND, serial, pairs.toList())

    @Test
    fun `aligned TEC follows the truth and the reported noise matches the code noise`() {
        val sigma = 1.0
        val random = Random(7)
        val tracker = TecTracker()
        var truth = 0.0
        repeat(120) { i ->
            truth = 3.0 + 0.004 * i
            val code = truth + random.nextGaussian() * sigma
            val phase = truth - 12.3
            tracker.update(epoch(i, pair(5, code, phase)), high)
            val row = tracker.snapshot().rows.single()
            if (i < TecTracker.MIN_ALIGN_EPOCHS - 1) {
                assertNull("第 ${i + 1} 个历元不该有对齐值", row.alignedTecu)
            } else {
                assertNotNull(row.alignedTecu)
            }
        }
        val row = tracker.snapshot().rows.single()
        val k = DualFreqMath.TECU_PER_METER
        val aligned = row.alignedTecu!!
        assertTrue("对齐值偏了 ${aligned - truth * k}", abs(aligned - truth * k) < sigma * k / 5)
        assertEquals(sigma * k, row.noiseTecu!!, sigma * k * 0.2)
        assertEquals(DualFreqMath.tecu(0.004 * 119), row.deltaTecu!!, 1e-9)
        assertEquals(119L, row.arcSeconds)
        assertEquals(0, row.slips)
    }

    @Test
    fun `a cycle slip starts a new arc and counts once`() {
        val tracker = TecTracker()
        repeat(60) { i -> tracker.update(epoch(i, pair(5, 5.0, 1.0 + 0.001 * i)), high) }
        assertEquals(DualFreqMath.tecu(0.059), tracker.snapshot().rows.single().deltaTecu!!, 1e-9)
        // 周跳那个历元的相位不能用
        tracker.update(epoch(60, pair(5, 5.0, null)), high)
        tracker.snapshot().rows.single().let {
            assertNull(it.deltaTecu)
            assertEquals(1, it.slips)
        }
        tracker.update(epoch(61, pair(5, 5.0, 7.0)), high)
        tracker.snapshot().rows.single().let {
            assertEquals(0.0, it.deltaTecu!!, 0.0)
            assertEquals(1, it.slips)
            assertEquals(0L, it.arcSeconds)
        }
    }

    @Test
    fun `cycle slip flags coming from the chip break the arc through pairing`() {
        val tracker = TecTracker()
        fun observations(i: Int, l5State: Int) = listOf(
            Fx.obs(RawConstellation.GPS, 5, Fx.L1_HZ, adr = 100.0 + i, pr = 2.0e7),
            Fx.obs(RawConstellation.GPS, 5, Fx.L5_HZ, adr = 98.0 + i, pr = 2.0e7 + 4.0, adrState = l5State),
        )
        repeat(10) { i -> tracker.update(TecEpoch(i * Fx.SECOND, 0, dualPairs(observations(i, RawState.ADR_VALID))), high) }
        val slip = RawState.ADR_VALID or RawState.ADR_CYCLE_SLIP
        tracker.update(TecEpoch(10 * Fx.SECOND, 0, dualPairs(observations(10, slip))), high)
        tracker.update(TecEpoch(11 * Fx.SECOND, 0, dualPairs(observations(11, RawState.ADR_VALID))), high)
        val row = tracker.snapshot().rows.single()
        assertEquals(1, row.slips)
        assertEquals(0.0, row.deltaTecu!!, 0.0)
    }

    @Test
    fun `a jump of 0_2 m in the phase difference breaks the arc`() {
        val tracker = TecTracker()
        repeat(10) { i -> tracker.update(epoch(i, pair(5, 5.0, 1.0)), high) }
        tracker.update(epoch(10, pair(5, 5.0, 1.2)), high)
        val row = tracker.snapshot().rows.single()
        assertEquals(1, row.slips)
        assertEquals(0.0, row.deltaTecu!!, 0.0)
    }

    @Test
    fun `a clock restart or a long gap also breaks the arc`() {
        val tracker = TecTracker()
        repeat(5) { i -> tracker.update(epoch(i, pair(5, 5.0, 1.0)), high) }
        tracker.update(epoch(5, pair(5, 5.0, 1.0), serial = 1), high)
        assertEquals(1, tracker.snapshot().rows.single().slips)
        tracker.update(epoch(10, pair(5, 5.0, 1.0), serial = 1), high)
        assertEquals(2, tracker.snapshot().rows.single().slips)
    }

    @Test
    fun `geometry and clock cancel and only the ionosphere is left`() {
        val gamma = DualFreqMath.GAMMA
        val random = Random(3)
        val tracker = TecTracker()
        var clock = 0.0
        repeat(120) { i ->
            val t = i.toDouble()
            val range = 2e7 + 500.0 * t
            clock += random.nextGaussian() * 300.0
            val iono = 3.0 + 0.1 * t / 119.0
            val observations = listOf(
                Fx.obs(RawConstellation.GPS, 5, Fx.L1_HZ, adr = range + clock - iono, pr = range + clock + iono),
                Fx.obs(RawConstellation.GPS, 5, Fx.L5_HZ, adr = range + clock - gamma * iono, pr = range + clock + gamma * iono),
            )
            tracker.update(TecEpoch(i * Fx.SECOND, 0, dualPairs(observations)), high)
        }
        val row = tracker.snapshot().rows.single()
        assertEquals(0, row.slips)
        val delta = row.deltaTecu!!
        assertEquals(0.616, delta, 0.01)
        assertEquals(0.1 / 0.16237, delta, 0.01)
        // 伪距没有噪声：对齐值就是真值
        assertEquals(DualFreqMath.tecu((gamma - 1) * 3.1), row.alignedTecu!!, 1e-6)
    }

    @Test
    fun `reference needs 30 seconds and switches only when another is 5 degrees higher`() {
        val tracker = TecTracker()
        var dirs = mapOf(g05 to SatDirection(50.0, 0.0), g12 to SatDirection(40.0, 0.0))
        fun step(i: Int) = tracker.update(epoch(i, pair(5, 5.0, 1.0), pair(12, 6.0, 2.0)), dirs)
        repeat(30) { step(it) }
        assertNull("满 30 秒之前没有参考星", tracker.snapshot().reference)
        step(30)
        assertEquals(g05, tracker.snapshot().reference!!.row.key)
        assertTrue(tracker.snapshot().chart.isNotEmpty())

        dirs = mapOf(g05 to SatDirection(50.0, 0.0), g12 to SatDirection(53.0, 0.0))
        step(31)
        assertEquals("只高 3° 不换", g05, tracker.snapshot().reference!!.row.key)
        dirs = mapOf(g05 to SatDirection(50.0, 0.0), g12 to SatDirection(56.0, 0.0))
        step(32)
        assertEquals(g12, tracker.snapshot().reference!!.row.key)
    }

    @Test
    fun `a reference missing for an epoch or two stays the reference`() {
        val tracker = TecTracker()
        val dirs = mapOf(g05 to SatDirection(59.0, 0.0), g12 to SatDirection(62.0, 0.0))
        repeat(31) { i -> tracker.update(epoch(i, pair(5, 5.0, 1.0), pair(12, 6.0, 2.0)), dirs) }
        assertEquals(g12, tracker.snapshot().reference!!.row.key)
        // 这一历元 G12 没配出双频对（L5 没有伪距）：弧段没断，还是它
        tracker.update(epoch(31, pair(5, 5.0, 1.0)), dirs)
        assertEquals(g12, tracker.snapshot().reference!!.row.key)
        tracker.update(epoch(32, pair(5, 5.0, 1.0), pair(12, 6.0, 2.0)), dirs)
        assertEquals(g12, tracker.snapshot().reference!!.row.key)
        assertEquals(0, tracker.snapshot().reference!!.row.slips)
        // 一对都没配出来的历元：参考星和曲线都还在
        tracker.update(epoch(33), dirs)
        assertEquals(g12, tracker.snapshot().reference?.row?.key)
        assertTrue(tracker.snapshot().chart.isNotEmpty())
        // G12 断开超过 3 秒（接不上了）才换
        tracker.update(epoch(34, pair(5, 5.0, 1.0)), dirs)
        tracker.update(epoch(35, pair(5, 5.0, 1.0)), dirs)
        assertEquals(g12, tracker.snapshot().reference!!.row.key)
        tracker.update(epoch(36, pair(5, 5.0, 1.0)), dirs)
        assertEquals(g05, tracker.snapshot().reference!!.row.key)
    }

    @Test
    fun `rows are sorted by elevation and capped`() {
        val tracker = TecTracker()
        val dirs = (1..15).associate { satelliteKey(RawConstellation.GPS, it) to SatDirection(it * 5.0, 0.0) }
        tracker.update(epoch(0, *Array(15) { pair(it + 1, 5.0, 1.0) }), dirs)
        val snap = tracker.snapshot()
        assertEquals(15, snap.dualCount)
        assertEquals(15, snap.rowTotal)
        assertEquals(TecTracker.MAX_ROWS, snap.rows.size)
        assertEquals(15, snap.rows.first().svid)
    }

    @Test
    fun `chart draws the phase line only for the current aligned arc`() {
        val tracker = TecTracker()
        repeat(40) { i -> tracker.update(epoch(i, pair(5, 5.0 + 0.001 * i, 1.0 + 0.001 * i)), high) }
        val chart = tracker.snapshot().chart
        assertEquals(40, chart.size)
        assertTrue(chart.all { it.phaseTecu.isFinite() })
        assertEquals(DualFreqMath.tecu(5.0).toFloat(), chart.first().phaseTecu, 1e-3f)

        // 周跳以后另起一段。每 2 秒一个历元：弧段满 30 秒、能当参考了，但只有 16 个历元，还没对齐，不画相位
        tracker.update(epoch(40, pair(5, 5.04, null)), high)
        for (k in 0..15) tracker.update(epoch(41 + 2 * k, pair(5, 5.0, 2.0 + 0.001 * k)), high)
        val unaligned = tracker.snapshot()
        assertNotNull(unaligned.reference)
        assertNull(unaligned.reference!!.row.alignedTecu)
        assertTrue(unaligned.chart.isNotEmpty())
        assertTrue(unaligned.chart.all { it.phaseTecu.isNaN() })

        // 新的一段满 30 个历元：只画新的一段，前一段的点不用新一段的偏移画
        for (k in 16..29) tracker.update(epoch(57 + k, pair(5, 5.0, 2.0 + 0.001 * k)), high)
        val aligned = tracker.snapshot().chart
        val firstArc = aligned.filter { it.nanos < 40 * Fx.SECOND }
        val secondArc = aligned.filter { it.nanos > 40 * Fx.SECOND }
        assertEquals(40, firstArc.size)
        assertEquals(30, secondArc.size)
        assertTrue(firstArc.all { it.phaseTecu.isNaN() })
        assertTrue(secondArc.all { it.phaseTecu.isFinite() })
    }

    @Test
    fun `alternating I and Q strength does not move the phase difference`() {
        val pairer = DualPairer()
        val tracker = TecTracker()
        val e11 = satelliteKey(RawConstellation.GALILEO, 11)
        // E1 的 B、C 两路 ADR 差四分之一周（约 4.8 cm，低于跳变阈值），载噪比轮流高
        val quarter = 0.0476
        repeat(40) { i ->
            val strongB = i % 2 == 0
            val observations = listOf(
                Fx.obs(RawConstellation.GALILEO, 11, Fx.L1_HZ, adr = 100.0 + 0.01 * i, cn0 = if (strongB) 45.0 else 40.0, codeType = "B"),
                Fx.obs(
                    RawConstellation.GALILEO,
                    11,
                    Fx.L1_HZ,
                    adr = 100.0 + 0.01 * i + quarter,
                    cn0 = if (strongB) 40.0 else 45.0,
                    codeType = "C",
                ),
                Fx.obs(RawConstellation.GALILEO, 11, Fx.L5_HZ, adr = 50.0 + 0.01 * i, codeType = "Q"),
            )
            tracker.update(TecEpoch(i * Fx.SECOND, 0, pairer.pairs(observations)), mapOf(e11 to SatDirection(60.0, 0.0)))
        }
        val row = tracker.snapshot().rows.single()
        assertEquals(0, row.slips)
        assertEquals(39L, row.arcSeconds)
        assertEquals(0.0, row.deltaTecu!!, 1e-9)
    }

    @Test
    fun `reset forgets everything`() {
        val tracker = TecTracker()
        repeat(40) { i -> tracker.update(epoch(i, pair(5, 5.0, 1.0)), high) }
        tracker.reset()
        val snap = tracker.snapshot()
        assertEquals(0, snap.dualCount)
        assertNull(snap.reference)
        assertTrue(snap.chart.isEmpty())
    }
}
