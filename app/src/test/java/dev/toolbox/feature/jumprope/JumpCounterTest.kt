package dev.toolbox.feature.jumprope

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class JumpCounterTest {

    /**
     * 按 100 Hz 生成合加速度（g）并直接喂给计数器，读数放在 z 轴上，加 σ = [noiseG] 的噪声。
     * 一跳：周期的前 45% 腾空，后 55% 是半个正弦的落地峰。
     */
    private class Sim(
        sensitivity: Sensitivity = Sensitivity.MEDIUM,
        seed: Long = 11,
        private val noiseG: Double = 0.05,
        private val rateHz: Int = 100,
    ) {
        var sens = sensitivity
        val counter = JumpCounter { sens }
        private val random = Random(seed)
        private val stepNanos = 1_000_000_000L / rateHz

        /** 下一条读数的时间。 */
        var t = 0L
            private set

        /** 最后一条读数的时间。 */
        val last: Long get() = t - stepNanos

        val snapshot: JumpSnapshot get() = counter.snapshot(last)

        fun push(g: Double): Sim {
            val z = (g + random.nextGaussian() * noiseG) * JumpRopeMath.G
            counter.add(t, 0f, 0f, z.toFloat())
            t += stepNanos
            return this
        }

        private fun count(seconds: Double) = Math.round(seconds * rateHz).toInt()

        /** 静止或平稳地拿着：[g] 倍重力 [seconds] 秒。 */
        fun hold(seconds: Double, g: Double = 1.0): Sim {
            repeat(count(seconds)) { push(g) }
            return this
        }

        /** 一跳：腾空 [flightG]，落地峰值 [peakG]。 */
        fun jump(periodS: Double = 0.4, peakG: Double = 3.0, flightG: Double = 0.1): Sim {
            val n = count(periodS)
            val flight = Math.round(n * 0.45).toInt()
            val contact = n - flight
            repeat(flight) { push(flightG) }
            repeat(contact) { i -> push(peakG * sin(PI * (i + 0.5) / contact)) }
            return this
        }

        fun jumps(n: Int, periodS: Double = 0.4, peakG: Double = 3.0): Sim {
            repeat(n) { jump(periodS, peakG) }
            return this
        }

        /** 时间戳直接跳过 [seconds] 秒（停止一阵再继续）。 */
        fun skip(seconds: Double): Sim {
            t += (seconds * 1e9).toLong()
            return this
        }

        /** 一个单独的候选：先腾空 0.1 s，再一个 3 g 的窄峰，然后平稳拿着，整段 [spanS] 秒。 */
        fun pulse(spanS: Double): Sim {
            val flight = count(0.1)
            val peak = count(0.08)
            repeat(flight) { push(0.1) }
            repeat(peak) { i -> push(3.0 * sin(PI * (i + 0.5) / peak)) }
            hold(spanS - (flight + peak).toDouble() / rateHz)
            return this
        }
    }

    @Test
    fun `thirty jumps at 2_5 per second are all counted`() {
        val sim = Sim().hold(1.0).jumps(30)
        val s = sim.snapshot
        assertEquals(30, s.count)
        assertEquals(30, s.best)
        assertEquals(30, s.streak)
        assertTrue(s.inRun)
        val cadence = s.cadence
        assertNotNull(cadence)
        assertEquals(150.0, cadence!!, 3.0)
        // 用时是第一下到最后一下：29 个间隔
        assertEquals(29 * 0.4, s.activeNanos / 1e9, 0.05)
    }

    @Test
    fun `two jumps and then calm count nothing`() {
        val sim = Sim().hold(0.5).jumps(2).hold(2.0)
        val s = sim.snapshot
        assertEquals(0, s.count)
        assertEquals(0, s.best)
        assertFalse(s.inRun)
        assertNull(s.cadence)
        assertEquals(2, sim.counter.candidates)
    }

    @Test
    fun `the third jump brings the count from zero straight to three`() {
        val sim = Sim().hold(0.5)
        sim.jump()
        assertEquals(0, sim.snapshot.count)
        sim.jump()
        assertEquals(0, sim.snapshot.count)
        sim.jump()
        assertEquals(3, sim.snapshot.count)
        sim.jump()
        assertEquals(4, sim.snapshot.count)
    }

    @Test
    fun `a knock when putting the phone away is not counted`() {
        // 塞进口袋：一下 2.5 g 的磕碰，1 秒后开始跳
        val sim = Sim().hold(0.5)
        repeat(10) { sim.push(0.1) }
        repeat(6) { i -> sim.push(2.5 * sin(PI * (i + 0.5) / 6)) }
        sim.hold(1.0).jumps(20)
        assertEquals(21, sim.counter.candidates)
        assertEquals(20, sim.snapshot.count)
        assertEquals(20, sim.snapshot.best)
    }

    @Test
    fun `uneven candidates do not make a run`() {
        val sim = Sim(noiseG = 0.0).hold(0.5).pulse(0.3).pulse(1.2).pulse(0.3)
        assertEquals(3, sim.counter.candidates)
        assertEquals(0, sim.snapshot.count)
        assertFalse(sim.snapshot.inRun)
    }

    @Test
    fun `walking with the phone in a pocket is not counted on medium`() {
        // 每 0.55 s 一步：峰值 1.3 g，最低 0.75 g
        val sim = Sim()
        val n = 30 * 100
        repeat(n) { i ->
            val ts = i / 100.0
            sim.push(1.025 + 0.275 * cos(2 * PI * ts / 0.55))
        }
        assertEquals(0, sim.counter.candidates)
        assertEquals(0, sim.snapshot.count)
    }

    @Test
    fun `a pause ends the streak but not the count`() {
        val sim = Sim().hold(0.5).jumps(10).hold(3.0).jumps(5)
        val s = sim.snapshot
        assertEquals(15, s.count)
        assertEquals(10, s.best)
        assertEquals(5, s.streak)
        // 两串各自从第一下到最后一下：9 + 4 个间隔，不含中间停的 3 秒
        assertEquals(13 * 0.4, s.activeNanos / 1e9, 0.05)
    }

    @Test
    fun `a double landing peak is one jump`() {
        // 落地是相隔 40 ms 的两个峰，中间最低 1.2 g，不到腾空线
        val landing = doubleArrayOf(2.0, 3.0, 2.0, 1.2, 2.0, 3.0, 2.0, 1.5, 1.2)
        val sim = Sim().hold(0.5)
        repeat(20) {
            repeat(18) { sim.push(0.1) }
            landing.forEach { sim.push(it) }
            repeat(40 - 18 - landing.size) { sim.push(1.0) }
        }
        assertEquals(20, sim.counter.candidates)
        assertEquals(20, sim.snapshot.count)
    }

    @Test
    fun `a second candidate within the refractory time is ignored`() {
        val sim = Sim(noiseG = 0.0).hold(0.5)
        repeat(15) { sim.push(0.1) }
        // 两个 3.5 g 的窄峰，峰顶相隔 100 ms，中间掉到腾空线以下
        repeat(2) {
            repeat(6) { i -> sim.push(3.5 * sin(PI * (i + 0.5) / 6)) }
            repeat(4) { sim.push(0.05) }
        }
        sim.hold(1.0)
        assertEquals(1, sim.counter.candidates)
    }

    @Test
    fun `soft landings need the high sensitivity`() {
        val medium = Sim(Sensitivity.MEDIUM).hold(0.5).jumps(20, peakG = 1.6)
        assertEquals(0, medium.snapshot.count)
        val high = Sim(Sensitivity.HIGH).hold(0.5).jumps(20, peakG = 1.6)
        assertEquals(20, high.snapshot.count)
    }

    @Test
    fun `changing the sensitivity takes effect on the next reading`() {
        val sim = Sim(Sensitivity.MEDIUM).hold(0.5).jumps(5, peakG = 1.6)
        assertEquals(0, sim.snapshot.count)
        sim.sens = Sensitivity.HIGH
        sim.jumps(5, peakG = 1.6)
        assertEquals(5, sim.snapshot.count)
    }

    @Test
    fun `stop and resume keeps counting without extra jumps`() {
        val sim = Sim().hold(0.5).jumps(10).skip(5.0).hold(0.3).jumps(10)
        val s = sim.snapshot
        assertEquals(20, s.count)
        assertEquals(10, s.best)
        assertEquals(10, s.streak)
        assertEquals(18 * 0.4, s.activeNanos / 1e9, 0.05)
    }

    @Test
    fun `a jump split across a resume is not counted twice`() {
        // 腾空到一半停止，5 秒后继续：断档前的「腾空过」不算，继续后第一条就是峰值也不数
        val sim = Sim(noiseG = 0.0).hold(0.5).jumps(5)
        repeat(10) { sim.push(0.1) }
        sim.skip(5.0)
        repeat(5) { sim.push(3.0) }
        assertEquals(5, sim.counter.candidates)
    }

    @Test
    fun `nan readings and gaps do not break counting`() {
        val counter = JumpCounter()
        assertTrue(counter.add(0L, Float.NaN, 0f, 0f).isNaN())
        val sim = Sim().hold(0.5).jumps(8)
        val before = sim.snapshot.count
        val g = sim.counter.add(sim.t, Float.NaN, Float.NaN, Float.NaN)
        assertTrue(g.isFinite())
        sim.counter.add(sim.t, Float.POSITIVE_INFINITY, 0f, 0f)
        sim.skip(0.5).jumps(8)
        val s = sim.snapshot
        assertTrue(s.count >= before)
        assertEquals(16, s.count)
    }

    @Test
    fun `time going backwards restarts the run but keeps the count`() {
        val sim = Sim().hold(0.5).jumps(6)
        val counter = sim.counter
        assertEquals(6, counter.snapshot(sim.last).count)
        counter.add(sim.last - 3_000_000_000L, 0f, 0f, JumpRopeMath.G.toFloat())
        val s = counter.snapshot(sim.last - 3_000_000_000L)
        assertEquals(6, s.count)
        assertFalse(s.inRun)
        assertEquals(0, s.streak)
    }

    @Test
    fun `one missed landing does not halve the cadence`() {
        val sim = Sim().hold(0.5).jumps(15).hold(0.4).jumps(5)
        val cadence = sim.snapshot.cadence
        assertNotNull(cadence)
        assertEquals(150.0, cadence!!, 5.0)
        assertEquals(20, sim.snapshot.count)
        assertTrue(sim.snapshot.inRun)
    }

    @Test
    fun `the run ends when no jump follows within the run gap`() {
        val sim = Sim().hold(0.5).jumps(6)
        assertTrue(sim.snapshot.inRun)
        sim.hold(1.7)
        val s = sim.snapshot
        assertFalse(s.inRun)
        assertEquals(0, s.streak)
        assertNull(s.cadence)
        assertEquals(6, s.count)
        assertEquals(6, s.best)
    }

    @Test
    fun `the filtered magnitude follows a steady phone`() {
        val counter = JumpCounter()
        var g = 0f
        repeat(50) { i -> g = counter.add(i * 10_000_000L, 0f, 0f, JumpRopeMath.G.toFloat()) }
        assertEquals(1f, g, 1e-4f)
    }
}
