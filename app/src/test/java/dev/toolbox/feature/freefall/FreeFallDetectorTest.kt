package dev.toolbox.feature.freefall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FreeFallDetectorTest {

    /** 一条合成读数：时间戳（纳秒）和合加速度（g）。 */
    private data class Sample(val t: Long, val m: Double)

    /**
     * 按 [rateHz] 采样 [durationS] 秒，第 i 条在 `offset + i / rate` 秒，值由 [f]（序号、秒）给出。
     * 时间戳从一个不为 0 的起点开始，和真实传感器一样。
     */
    private fun signal(rateHz: Int, durationS: Double, offsetFraction: Double = 0.37, f: (Int, Double) -> Double): List<Sample> {
        val count = (durationS * rateHz).toInt()
        return (0 until count).map { i ->
            val s = (i + offsetFraction) / rateHz
            Sample(T0 + (s * 1e9).toLong(), f(i, s))
        }
    }

    /** 折线：[knots] 是 (秒, g) 的拐点，拐点之间线性，最后一个之后保持。 */
    private fun piecewise(vararg knots: Pair<Double, Double>): (Double) -> Double = { s ->
        when {
            s <= knots.first().first -> knots.first().second
            s >= knots.last().first -> knots.last().second
            else -> {
                val k = knots.indexOfLast { it.first <= s }
                val (s0, v0) = knots[k]
                val (s1, v1) = knots[k + 1]
                v0 + (v1 - v0) * (s - s0) / (s1 - s0)
            }
        }
    }

    /** 全放在 z 轴喂给检测器，收集所有事件。 */
    private fun run(samples: List<Sample>, detector: FreeFallDetector = FreeFallDetector()): List<FallEvent> =
        samples.mapNotNull { detector.add(it.t, 0f, 0f, (it.m * FreeFallMath.G).toFloat()) }

    /** 静止 0.5 s → 40 ms 降到 0.02 g → 保持到 [riseAt] → [riseS] 秒内升到 [peak] → 回到 1 g。 */
    private fun drop(fallHold: Double, riseS: Double = 0.03, peak: Double = 6.0, low: Double = 0.02): Pair<(Double) -> Double, Double> {
        val riseAt = 0.54 + fallHold
        val f = piecewise(
            0.0 to 1.0,
            0.5 to 1.0,
            0.54 to low,
            riseAt to low,
            riseAt + riseS to peak,
            riseAt + riseS + 0.05 to 1.0,
        )
        // 0.5 g 过线的时刻
        val release = 0.5 + 0.04 * (1.0 - FreeFallMath.LOW_G) / (1.0 - low)
        return f to (riseAt - release)
    }

    private fun assertLanded(events: List<FallEvent>, expectedS: Double, toleranceS: Double) {
        assertEquals("应当正好一个事件：$events", 1, events.size)
        val landed = events.single() as? FallEvent.Landed ?: error("不是落地：$events")
        val actual = FreeFallMath.nanosToSeconds(landed.fallNanos)
        assertTrue("时长 $actual，期望 $expectedS ± $toleranceS", abs(actual - expectedS) <= toleranceS)
    }

    @Test
    fun `clean drop is timed within one sample interval at 100, 200 and 400 Hz`() {
        for (rate in listOf(100, 200, 400)) {
            val (f, expected) = drop(fallHold = 0.4)
            val events = run(signal(rate, 1.5) { _, s -> f(s) })
            assertLanded(events, expected, 1.0 / rate + 0.001)
            val landed = events.single() as FallEvent.Landed
            assertEquals("间隔应当约等于采样间隔（$rate Hz）", 1e9 / rate, landed.intervalNanos.toDouble(), 1e9 / rate * 0.05)
        }
    }

    @Test
    fun `soft landing is timed from where the force starts to rise`() {
        val (f, expected) = drop(fallHold = 0.4, riseS = 0.05, peak = 3.0)
        assertLanded(run(signal(400, 1.5) { _, s -> f(s) }), expected, 0.005)
    }

    @Test
    fun `steady tumbling at 0_3 g still lands`() {
        val (f, expected) = drop(fallHold = 0.4, low = 0.3)
        assertLanded(run(signal(200, 1.5) { _, s -> f(s) }), expected, 1.0 / 200 + 0.001)
    }

    @Test
    fun `a single blip above the line in mid fall does not end it`() {
        val (f, _) = drop(fallHold = 0.4, low = 0.05)
        val clean = signal(200, 1.5) { _, s -> f(s) }
        // 下落中间（约 0.75 s）一条 0.7 g
        val blipAt = clean.indexOfFirst { (it.t - T0) / 1e9 >= 0.75 }
        val blipped = clean.mapIndexed { i, sample -> if (i == blipAt) sample.copy(m = 0.7) else sample }
        val a = run(clean).single() as FallEvent.Landed
        val b = run(blipped).single() as FallEvent.Landed
        // 那一条不进下落均值，落地线因此挪了一点点，时长只差几微秒
        assertEquals(a.fallNanos.toDouble(), b.fallNanos.toDouble(), 100_000.0)
    }

    @Test
    fun `noisy readings stay within one sample interval`() {
        val random = java.util.Random(42)
        val (f, expected) = drop(fallHold = 0.4)
        val samples = signal(200, 1.5) { _, s -> f(s) + random.nextGaussian() * 0.02 }
        assertLanded(run(samples), expected, 1.0 / 200 + 0.001)
    }

    @Test
    fun `shaking without ever holding still never arms`() {
        val fall = piecewise(1.0 to 1.0, 1.04 to 0.02, 1.44 to 0.02, 1.47 to 6.0, 1.52 to 1.0)
        val samples = signal(200, 2.0) { i, s -> if (s < 1.0) (if (i % 2 == 0) 0.5 else 1.6) else fall(s) }
        assertEquals(emptyList<FallEvent>(), run(samples))
    }

    @Test
    fun `an upward push after holding still is rejected as a throw`() {
        val f = piecewise(
            0.0 to 1.0, 0.5 to 1.0, 0.51 to 2.0, 0.65 to 2.0, 0.69 to 0.02,
            1.1 to 0.02, 1.13 to 6.0, 1.2 to 1.0,
        )
        assertEquals(listOf(FallEvent.Rejected(FallReject.THROWN)), run(signal(200, 1.5) { _, s -> f(s) }))
    }

    @Test
    fun `weightlessness that ends without an impact is rejected`() {
        val f = piecewise(0.0 to 1.0, 0.5 to 1.0, 0.54 to 0.02, 0.94 to 0.02, 1.24 to 1.0)
        assertEquals(listOf(FallEvent.Rejected(FallReject.NO_IMPACT)), run(signal(200, 1.5) { _, s -> f(s) }))
    }

    @Test
    fun `a fall shorter than the minimum is ignored and the next one still counts`() {
        val f = piecewise(
            0.0 to 1.0, 0.5 to 1.0, 0.51 to 0.02, 0.565 to 0.02, 0.575 to 6.0, 0.6 to 1.0,
            1.3 to 1.0, 1.31 to 0.02, 1.71 to 0.02, 1.74 to 6.0, 1.8 to 1.0,
        )
        // 第二次：0.5 g 过线在 1.31 − 10 ms × 0.5 / 0.98 处
        val release = 1.30 + 0.01 * 0.5 / 0.98
        assertLanded(run(signal(200, 2.0) { _, s -> f(s) }), 1.71 - release, 1.0 / 200 + 0.001)
    }

    @Test
    fun `weightlessness longer than a second is rejected`() {
        val f = piecewise(0.0 to 1.0, 0.5 to 1.0, 0.54 to 0.02, 1.64 to 0.02, 1.67 to 6.0, 1.72 to 1.0)
        assertEquals(listOf(FallEvent.Rejected(FallReject.TOO_LONG)), run(signal(200, 2.0) { _, s -> f(s) }))
    }

    @Test
    fun `a gap in mid fall resets without an event`() {
        val (f, _) = drop(fallHold = 0.4)
        val samples = signal(200, 1.5) { _, s -> f(s) }.filterNot { (it.t - T0) / 1e9 in 0.7..0.8 }
        assertEquals(emptyList<FallEvent>(), run(samples))
    }

    @Test
    fun `timestamps going backwards reset without crashing`() {
        val (f, _) = drop(fallHold = 0.4)
        val samples = signal(200, 1.5) { _, s -> f(s) }
        val shuffled = samples.take(150) + samples[100] + samples.drop(150)
        // 倒退的那一条让检测器回到「没拿稳」，那一次下落就不测了
        assertEquals(emptyList<FallEvent>(), run(shuffled))
    }

    @Test
    fun `a repeated reading in mid fall is skipped and the drop still lands`() {
        val (f, expected) = drop(fallHold = 0.4)
        val samples = signal(200, 1.5) { _, s -> f(s) }
        val plain = run(samples)
        // 0.75 s 处在失重段中间：同一条读数再来一次（精度变化时数据流就是这样补发的）
        val i = samples.indexOfFirst { (it.t - T0) / 1e9 >= 0.75 }
        val detector = FreeFallDetector()
        run(samples.take(i + 1), detector)
        assertEquals(FallPhase.FALLING, detector.phase)
        val repeated = run(samples.take(i + 1) + samples[i] + samples.drop(i + 1))
        assertLanded(repeated, expected, 1.0 / 200 + 0.001)
        assertEquals(plain, repeated)
    }

    @Test
    fun `a repeated reading while holding still keeps the ready timer`() {
        val detector = FreeFallDetector()
        val still = signal(200, 0.35) { _, _ -> 1.0 }
        // 每条都重复一次也照样在 0.3 秒后可以松手
        run(still.flatMap { listOf(it, it) }, detector)
        assertEquals(FallPhase.READY, detector.phase)
    }

    @Test
    fun `holding still for over a minute times out once`() {
        assertEquals(listOf(FallEvent.Rejected(FallReject.TIMEOUT)), run(signal(200, 61.0) { _, _ -> 1.0 }))
    }

    @Test
    fun `phase is ready after holding still and settling after shaking`() {
        val detector = FreeFallDetector()
        val still = signal(200, 0.35) { _, _ -> 1.0 }
        run(still.take(20), detector)
        assertEquals(FallPhase.SETTLING, detector.phase)
        run(still.drop(20), detector)
        assertEquals(FallPhase.READY, detector.phase)
        val last = still.last().t
        val shake = (1..80).map { i -> Sample(last + i * 5_000_000L, if (i % 2 == 0) 0.5 else 1.6) }
        run(shake, detector)
        assertEquals(FallPhase.SETTLING, detector.phase)
    }

    @Test
    fun `phase is falling while weightless`() {
        val (f, _) = drop(fallHold = 0.4)
        val detector = FreeFallDetector()
        run(signal(200, 0.7) { _, s -> f(s) }, detector)
        assertEquals(FallPhase.FALLING, detector.phase)
    }

    private companion object {
        const val T0 = 5_000_000_000L
    }
}
