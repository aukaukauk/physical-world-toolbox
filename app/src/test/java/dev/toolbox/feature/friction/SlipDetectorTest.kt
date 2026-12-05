package dev.toolbox.feature.friction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class SlipDetectorTest {

    /** 一条合成读数（m/s²）。 */
    private class Sample(val t: Long, val x: Float, val y: Float, val z: Float)

    /** 手机在板上的摆法：坡向落在哪个轴上，屏幕朝上还是朝下。 */
    private enum class Pose { PORTRAIT_UP, SIDEWAYS_DOWN }

    /**
     * 按 100 Hz 生成读数，各轴加 σ = 0.02 m/s² 的噪声。静止时比力 = g(0, sin θ, cos θ)；
     * 滑动时面内分量换成 μk·g·cos θ。
     */
    private class Sim(private val pose: Pose = Pose.PORTRAIT_UP, seed: Long = 7, private val rateHz: Int = 100) {
        val samples = ArrayList<Sample>()
        private val random = Random(seed)
        private val stepNanos = 1_000_000_000L / rateHz
        private var index = 0L
        private var offsetNanos = 0L

        /** 下一条读数的时间（从开始算的秒）。 */
        val nowS: Double get() = (index * stepNanos + offsetNanos) / 1e9

        /** 板子按 [angle]（这一段开始后的秒 → 度）走 [durationS] 秒，手机静止在板上。 */
        fun board(durationS: Double, angle: (Double) -> Double): Sim {
            repeat(count(durationS)) { i ->
                val th = Math.toRadians(angle(i.toDouble() / rateHz))
                push(G * sin(th), G * cos(th))
            }
            return this
        }

        /** 从 [from] 度按 [degPerS] 抬到 [to] 度。 */
        fun lift(from: Double, to: Double, degPerS: Double): Sim =
            board((to - from) / degPerS) { s -> from + degPerS * s }

        fun hold(angleDeg: Double, durationS: Double): Sim = board(durationS) { angleDeg }

        /** 在 [angleDeg] 的板上以动摩擦 [muK] 滑 [durationS] 秒。 */
        fun slide(angleDeg: Double, muK: Double, durationS: Double): Sim {
            val n = G * cos(Math.toRadians(angleDeg))
            repeat(count(durationS)) { push(muK * n, n) }
            return this
        }

        /** 一条撞到挡板的读数：合加速度 [g] 倍重力，多出来的都在面内。 */
        fun impact(angleDeg: Double, g: Double = 1.6): Sim {
            val n = G * cos(Math.toRadians(angleDeg))
            push(sqrt((g * G) * (g * G) - n * n), n)
            return this
        }

        /** 一条任意的读数（面内、法向分量）。 */
        fun raw(planar: Double, normal: Double): Sim {
            push(planar, normal)
            return this
        }

        /** 断档 [durationS] 秒：这段时间没有读数。 */
        fun gap(durationS: Double): Sim {
            offsetNanos += (durationS * 1e9).toLong()
            return this
        }

        private fun count(durationS: Double): Int = Math.round(durationS * rateHz).toInt()

        private fun push(planar: Double, normal: Double) {
            val t = T0 + index * stepNanos + offsetNanos
            index++
            fun noise() = random.nextGaussian() * NOISE
            val sample = when (pose) {
                Pose.PORTRAIT_UP -> Sample(t, noise().toFloat(), (planar + noise()).toFloat(), (normal + noise()).toFloat())
                Pose.SIDEWAYS_DOWN -> Sample(t, (planar + noise()).toFloat(), noise().toFloat(), (-normal + noise()).toFloat())
            }
            samples += sample
        }
    }

    private fun run(sim: Sim, detector: SlipDetector = SlipDetector()): List<SlipEvent> =
        sim.samples.mapNotNull { detector.add(it.t, it.x, it.y, it.z) }

    private fun locked(events: List<SlipEvent>): SlipEvent.Locked {
        assertEquals("应当正好一个事件：$events", 1, events.size)
        return events.single() as? SlipEvent.Locked ?: error("不是锁定：$events")
    }

    /** 0° 起按 [rate] 抬到 25°，以 μk = 0.35 滑 [slideS] 秒，撞一下，停在挡板上。 */
    private fun standardSlip(rate: Double = 2.0, slideS: Double = 0.3, pose: Pose = Pose.PORTRAIT_UP): Sim =
        Sim(pose)
            .lift(0.0, 25.0, rate)
            .slide(25.0, 0.35, slideS)
            .impact(25.0)
            .hold(25.0, 0.5)

    @Test
    fun `slow lift then slide locks the slip angle and the kinetic friction`() {
        val event = locked(run(standardSlip()))
        assertTrue("θs = ${event.angleDeg}", event.angleDeg in 24.5..25.3)
        assertEquals(FrictionMath.mu(event.angleDeg), event.mu, 1e-12)
        val kinetic = assertNotNullAndGet(event.kineticMu)
        assertEquals(0.35, kinetic, 0.02)
        assertFalse(event.fast)
        assertFalse(event.manual)
    }

    @Test
    fun `a 100 ms slide still locks but gives no kinetic friction`() {
        val event = locked(run(standardSlip(slideS = 0.1)))
        assertTrue("θs = ${event.angleDeg}", event.angleDeg in 24.5..25.3)
        assertNull(event.kineticMu)
    }

    @Test
    fun `a 40 ms slide is shorter than the hold time and does not lock`() {
        assertTrue(run(standardSlip(slideS = 0.04)).isEmpty())
    }

    @Test
    fun `past 70 degrees without sliding is too steep`() {
        val events = run(Sim().lift(0.0, 71.0, 10.0).hold(71.0, 0.4))
        assertEquals(listOf<SlipEvent>(SlipEvent.TooSteep), events)
    }

    @Test
    fun `standing the phone up counts toward too steep`() {
        // 80° 时法向分量只有 0.17 g，读数不进时间窗，但照样计时
        val events = run(Sim().lift(0.0, 60.0, 10.0).hold(80.0, 0.4))
        assertEquals(listOf<SlipEvent>(SlipEvent.TooSteep), events)
    }

    @Test
    fun `starting at 12 degrees is not flat`() {
        val events = run(Sim().hold(12.0, 0.5).lift(12.0, 20.0, 2.0))
        assertEquals(listOf<SlipEvent>(SlipEvent.NotFlat), events)
    }

    @Test
    fun `holding the phone upright at start is not flat`() {
        // 竖着拿在手里点「开始」：法向分量只有 0.1 g，应当提示先放平，而不是太陡
        val sim = Sim()
        repeat(40) { sim.raw(planar = 0.99 * G, normal = 0.1 * G) }
        assertEquals(listOf<SlipEvent>(SlipEvent.NotFlat), run(sim))
    }

    @Test
    fun `starting at 8 degrees is flat enough`() {
        assertTrue(run(Sim().hold(8.0, 0.5).lift(8.0, 20.0, 2.0)).isEmpty())
    }

    @Test
    fun `hand shake of half a degree at 3 Hz does not lock`() {
        val sim = Sim().board(15.0) { s -> 2.0 * s + 0.5 * sin(2 * PI * 3.0 * s) }.hold(30.0, 1.0)
        assertTrue(run(sim).isEmpty())
    }

    @Test
    fun `lowering the board at 2 degrees per second does not lock on medium`() {
        val sim = Sim().lift(0.0, 20.0, 2.0).board(2.0) { s -> 20.0 - 2.0 * s }.hold(16.0, 0.5)
        assertTrue(run(sim).isEmpty())
    }

    /** 1°/s 抬到 25°，滑的时候视在倾角只掉 1.2°。 */
    private fun smallDrop(): Sim {
        val muK = FrictionMath.mu(25.0 - 1.2)
        return Sim().lift(0.0, 25.0, 1.0).slide(25.0, muK, 0.5).impact(25.0).hold(25.0, 0.5)
    }

    @Test
    fun `a 1_2 degree drop locks on high but not on medium`() {
        assertTrue(run(smallDrop(), SlipDetector { Sensitivity.MEDIUM }).isEmpty())
        val event = locked(run(smallDrop(), SlipDetector { Sensitivity.HIGH }))
        assertTrue("θs = ${event.angleDeg}", event.angleDeg in 24.5..25.3)
    }

    @Test
    fun `sensitivity is read on every sample`() {
        var sensitivity = Sensitivity.MEDIUM
        val detector = SlipDetector { sensitivity }
        val sim = smallDrop()
        val switchAt = sim.samples.size - 120
        val events = sim.samples.mapIndexedNotNull { i, s ->
            if (i == switchAt) sensitivity = Sensitivity.HIGH
            detector.add(s.t, s.x, s.y, s.z)
        }
        locked(events)
    }

    @Test
    fun `single-sample spikes do not lock`() {
        val sim = Sim()
            .lift(0.0, 15.0, 2.0)
            // 一条往上的毛刺、一条往下的毛刺
            .raw(planar = 30.0, normal = 3.0)
            .lift(15.0, 18.0, 2.0)
            .raw(planar = 0.0, normal = 9.8)
            .lift(18.0, 20.0, 2.0)
            .hold(20.0, 1.0)
        assertTrue(run(sim).isEmpty())
    }

    @Test
    fun `manual lock takes the largest settled angle`() {
        val sim = Sim().lift(0.0, 20.0, 2.0).slide(20.0, FrictionMath.mu(19.5), 0.5)
        val detector = SlipDetector()
        assertTrue(run(sim, detector).isEmpty())
        val event = detector.lockManual() as SlipEvent.Locked
        assertEquals(20.0, event.angleDeg, 0.3)
        assertEquals(FrictionMath.mu(event.angleDeg), event.mu, 1e-12)
        assertTrue(event.manual)
        assertNull(event.kineticMu)
        assertFalse(event.fast)
        // 锁过以后不再报
        assertNull(detector.lockManual())
        assertNull(detector.add(Long.MAX_VALUE / 2, 0f, 0f, 9.8f))
    }

    @Test
    fun `manual lock ignores the last 0_3 seconds`() {
        // 最后 0.2 s 才抬到 20°：点之前那一下手指按动的部分不算
        val sim = Sim().lift(0.0, 10.0, 2.0).hold(10.0, 0.5).lift(10.0, 20.0, 50.0)
        val detector = SlipDetector()
        run(sim, detector)
        val event = detector.lockManual() as SlipEvent.Locked
        assertEquals(10.0, event.angleDeg, 0.3)
    }

    @Test
    fun `manual lock below 3 degrees gives nothing`() {
        val detector = SlipDetector()
        val sim = Sim().lift(0.0, 2.0, 2.0).hold(2.0, 0.5)
        run(sim, detector)
        assertNull(detector.lockManual())
        // 没锁成，之后照常判：同一个检测器接着抬、滑、撞，自动锁定
        val before = sim.samples.size
        sim.lift(2.0, 25.0, 2.0).slide(25.0, 0.35, 0.3).impact(25.0)
        val events = sim.samples.drop(before).mapNotNull { detector.add(it.t, it.x, it.y, it.z) }
        val event = locked(events)
        assertFalse(event.manual)
        assertTrue("θs = ${event.angleDeg}", event.angleDeg in 24.5..25.3)
    }

    @Test
    fun `phone sideways and face down gives the same result`() {
        val up = locked(run(standardSlip()))
        val down = locked(run(standardSlip(pose = Pose.SIDEWAYS_DOWN)))
        assertTrue("θs = ${down.angleDeg}", down.angleDeg in 24.5..25.3)
        assertEquals(up.angleDeg, down.angleDeg, 0.2)
        assertEquals(0.35, assertNotNullAndGet(down.kineticMu), 0.02)
        assertFalse(down.fast)
    }

    @Test
    fun `lifting at 6 degrees per second is flagged as fast`() {
        val event = locked(run(standardSlip(rate = 6.0)))
        assertTrue(event.fast)
    }

    @Test
    fun `a half-second gap neither crashes nor locks`() {
        val sim = Sim().lift(0.0, 12.0, 2.0).gap(0.5).lift(13.0, 20.0, 2.0).hold(20.0, 1.0)
        assertTrue(run(sim).isEmpty())
    }

    @Test
    fun `a gap in the middle of a slide drops that slide`() {
        val sim = Sim().lift(0.0, 25.0, 2.0).slide(25.0, 0.35, 0.15).gap(0.5).hold(25.0, 1.0)
        assertTrue(run(sim).isEmpty())
    }

    @Test
    fun `timestamps going back reset the window instead of locking`() {
        val detector = SlipDetector()
        val first = Sim(seed = 1).lift(0.0, 20.0, 2.0)
        run(first, detector)
        // 同一段时间戳从头再来一遍：时间倒退，不应当把 20° → 0° 当成滑动
        assertTrue(run(Sim(seed = 2).lift(0.0, 20.0, 2.0), detector).isEmpty())
    }

    @Test
    fun `live shows the angle, the lift rate and freezes once sliding`() {
        val detector = SlipDetector()
        assertNull(detector.live())
        val sim = Sim().lift(0.0, 20.0, 2.0)
        run(sim, detector)
        val live = assertNotNullAndGet(detector.live())
        assertEquals(20.0, live.angleDeg, 0.3)
        assertEquals(2.0, assertNotNullAndGet(live.liftRate), 0.3)
        assertFalse(live.sliding)

        val sliding = SlipDetector()
        run(Sim().lift(0.0, 25.0, 2.0).slide(25.0, 0.35, 0.15), sliding)
        val frozen = assertNotNullAndGet(sliding.live())
        assertTrue(frozen.sliding)
        assertTrue("θ = ${frozen.angleDeg}", frozen.angleDeg in 24.5..25.3)
    }

    @Test
    fun `lift rate needs 0_4 seconds of readings`() {
        val detector = SlipDetector()
        run(Sim().lift(0.0, 0.6, 2.0), detector)
        assertNull(assertNotNullAndGet(detector.live()).liftRate)
    }

    @Test
    fun `a sliding phone that leaves the board ends the slide`() {
        // 滑着滑着法向分量没了（掉下板子）：按滑动结束算，不等「太陡」
        val sim = Sim().lift(0.0, 25.0, 2.0).slide(25.0, 0.35, 0.3).raw(0.0, 0.5).raw(0.0, 0.5)
        val event = locked(run(sim))
        assertEquals(0.35, assertNotNullAndGet(event.kineticMu), 0.02)
    }

    @Test
    fun `nothing is reported after the first event`() {
        val detector = SlipDetector()
        val events = run(standardSlip().lift(25.0, 75.0, 10.0).hold(75.0, 1.0), detector)
        assertEquals(1, events.size)
        assertTrue(events.single() is SlipEvent.Locked)
    }

    @Test
    fun `faster sampling from another subscriber gives the same result`() {
        val sim = Sim(rateHz = 400).lift(0.0, 25.0, 2.0).slide(25.0, 0.35, 0.3).impact(25.0).hold(25.0, 0.5)
        val event = locked(run(sim))
        assertTrue("θs = ${event.angleDeg}", event.angleDeg in 24.5..25.3)
        assertEquals(0.35, assertNotNullAndGet(event.kineticMu), 0.02)
    }

    private fun <T : Any> assertNotNullAndGet(value: T?): T = value ?: throw AssertionError("不应当为 null")

    private companion object {
        const val G = FrictionMath.G
        const val NOISE = 0.02
        const val T0 = 123_456_789_000L
    }
}
