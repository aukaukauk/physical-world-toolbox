package dev.toolbox.feature.timegrapher

import dev.toolbox.feature.actimer.emulatorLikeMic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** 校表仪：已知摆频、日差、偏振、摆幅的合成嘀嗒序列。 */
class TimegrapherTest {

    private val rate = 48_000
    private val frame = 960

    /** 一下撞击：5 kHz 的衰减正弦（时间常数 0.25 ms），从 [at] 秒开始。 */
    private fun FloatArray.burst(at: Double, amplitude: Double) {
        val start = (at * rate).toInt()
        for (n in start until minOf(size, start + rate / 500)) {
            val t = n.toDouble() / rate - at
            if (t < 0) continue
            this[n] = (this[n] + amplitude * sin(2 * PI * 5000 * t) * exp(-t / 0.00025)).toFloat()
        }
    }

    /**
     * 合成一只表：摆频 [bph]、日差 [secondsPerDay]、偏振 [beatErrorMs]（嗒比两个嘀的正中晚这么多）、
     * 摆幅 [amplitude]（提升角 [lift]）。每一声三下：解锁、1.2 ms 后的冲击、按摆幅算出的落下。
     * [keep] 决定第 k 声要不要（模拟听漏）。
     */
    private fun watch(
        bph: Int,
        secondsPerDay: Double,
        beatErrorMs: Double,
        seconds: Double = 10.0,
        amplitude: Double = 280.0,
        lift: Double = 52.0,
        noiseSigma: Double = 0.0005,
        seed: Int = 9,
        keep: (Int) -> Boolean = { true },
    ): FloatArray {
        val r = Random(seed)
        val half = noiseSigma * 1.732
        val out = FloatArray((seconds * rate).toInt()) { if (half > 0) r.nextDouble(-half, half).toFloat() else 0f }
        val period = TimegrapherMath.periodForRate(bph, secondsPerDay)
        val drop = TimegrapherMath.delayForAmplitude(amplitude, 3600.0 / bph, lift)
        var k = 0
        while (true) {
            val t = 0.2 + k * period + if (k % 2 == 1) beatErrorMs / 1000 else 0.0
            if (t + 0.04 > seconds) break
            if (keep(k)) {
                out.burst(t, 0.025)
                out.burst(t + 0.0012, 0.035)
                out.burst(t + drop, 0.05)
            }
            k++
        }
        return out
    }

    private fun TimegrapherEngine.feed(signal: FloatArray, jitterNanos: Long = 10_000_000L): List<TimegrapherSnapshot> {
        val out = ArrayList<TimegrapherSnapshot>()
        val r = Random(4)
        var last = 0L
        var i = 0
        var k = 0
        while (i + frame <= signal.size) {
            val ts = maxOf(last + 1, 1_000_000_000L + (k + 1) * 20_000_000L + r.nextLong(jitterNanos))
            last = ts
            process(signal.copyOfRange(i, i + frame), rate, ts)?.let(out::add)
            i += frame
            k++
        }
        return out
    }

    private fun analyze(signal: FloatArray, nominal: Int? = null, lift: Double = 52.0): TickAnalysis? =
        TimegrapherEngine({ nominal }, { lift }).feed(signal).last().analysis

    @Test
    fun `every standard beat rate is recognised with rate and beat error`() {
        for (bph in TimegrapherMath.STANDARD_BPH) {
            val a = analyze(watch(bph, secondsPerDay = 12.5, beatErrorMs = 0.6))
            assertNotNull("$bph 应当有结果", a)
            a!!
            assertEquals(bph, a.bph)
            assertTrue(a.autoDetected)
            assertEquals("日差 @ $bph", 12.5, a.rateSecondsPerDay, 1.0)
            assertEquals("偏振 @ $bph", 0.6, a.beatErrorMs, 0.1)
            assertTrue(a.jitterMs < 0.1)
        }
    }

    @Test
    fun `slow and very fast watches are measured too`() {
        val slow = analyze(watch(28_800, secondsPerDay = -45.0, beatErrorMs = 0.2))!!
        assertEquals(-45.0, slow.rateSecondsPerDay, 1.0)
        val wild = analyze(watch(21_600, secondsPerDay = 600.0, beatErrorMs = 1.5))!!
        assertEquals(21_600, wild.bph)
        assertEquals(600.0, wild.rateSecondsPerDay, 2.0)
        assertEquals(1.5, wild.beatErrorMs, 0.1)
    }

    @Test
    fun `amplitude comes from the unlock to drop delay and the lift angle`() {
        for (amp in listOf(220.0, 280.0, 310.0)) {
            val a = analyze(watch(28_800, secondsPerDay = 3.0, beatErrorMs = 0.3, amplitude = amp))!!
            assertEquals("摆幅 $amp", amp, a.amplitudeDegrees!!, 12.0)
        }
        // 提升角填错，摆幅跟着按比例错（同样的时间差，提升角 44° 时读数约是 52° 时的 44/52）
        val wrongLift = analyze(watch(28_800, secondsPerDay = 3.0, beatErrorMs = 0.3, amplitude = 280.0), lift = 44.0)!!
        assertEquals(280.0 * 44 / 52, wrongLift.amplitudeDegrees!!, 12.0)
    }

    @Test
    fun `amplitude formula round trips`() {
        val delay = TimegrapherMath.delayForAmplitude(275.0, 0.125, 52.0)
        assertEquals(275.0, TimegrapherMath.amplitudeFromDelay(delay, 0.125, 52.0)!!, 1e-9)
        // 52° 提升角、28800 次/时、摆幅 280° 时约 7.4 ms
        assertEquals(0.0074, TimegrapherMath.delayForAmplitude(280.0, 0.125, 52.0), 0.0001)
        assertNull(TimegrapherMath.amplitudeFromDelay(0.0005, 0.125, 52.0))
    }

    @Test
    fun `missed ticks and timestamp jitter do not bias the rate`() {
        val a = TimegrapherEngine().feed(
            watch(28_800, secondsPerDay = -8.0, beatErrorMs = 0.4, keep = { it % 7 != 3 && it % 11 != 5 }),
            jitterNanos = 18_000_000L,
        ).last().analysis!!
        assertEquals(28_800, a.bph)
        assertEquals(-8.0, a.rateSecondsPerDay, 1.0)
        assertEquals(0.4, a.beatErrorMs, 0.1)
    }

    @Test
    fun `a manually chosen beat rate is used, and a wrong one gives no result`() {
        val signal = watch(21_600, secondsPerDay = 5.0, beatErrorMs = 0.5)
        val right = analyze(signal, nominal = 21_600)!!
        assertFalse(right.autoDetected)
        assertEquals(5.0, right.rateSecondsPerDay, 1.0)
        assertNull(analyze(signal, nominal = 28_800))
    }

    @Test
    fun `plain noise gives no result`() {
        val out = TimegrapherEngine().feed(watch(28_800, 0.0, 0.0, keep = { false }))
        assertNull(out.last().analysis)
        assertTrue(out.last().beatsHeard < 10)
    }

    @Test
    fun `a stream that starts with zeros and then has only quantisation noise hears no beats`() {
        // 模拟器的麦克风：开头一段 0，之后是量化噪声，中间偶尔夹一小段 0。之前噪声从那段 0 起步、往上跟得慢，满屏都是「嘀嗒」
        val out = TimegrapherEngine().feed(emulatorLikeMic(rate * 10))
        assertNull(out.last().analysis)
        assertTrue("听到 ${out.last().beatsHeard} 声", out.last().beatsHeard < 3)
        // 同样的底噪上，表还是照常量
        val signal = watch(28_800, secondsPerDay = 4.0, beatErrorMs = 0.5, noiseSigma = 0.0)
        val floor = emulatorLikeMic(signal.size)
        for (i in signal.indices) signal[i] += floor[i]
        val a = analyze(signal)!!
        assertEquals(28_800, a.bph)
        assertEquals(4.0, a.rateSecondsPerDay, 1.0)
        assertEquals(0.5, a.beatErrorMs, 0.1)
    }

    @Test
    fun `the trace slopes up for a fast watch and alternates tick and tock`() {
        // 20 s：最近 15 s 里有 120 声以上
        val a = analyze(watch(28_800, secondsPerDay = 200.0, beatErrorMs = 0.0, seconds = 20.0))!!
        assertEquals(TimegrapherMath.PLOT_BEATS, a.plotMs.size)
        assertEquals(0, a.plotIndex.last())
        // 走快：每一声都比标称早一点，偏差越来越负
        assertTrue(a.plotMs.first() > a.plotMs.last())
        assertTrue(a.plotOdd.toList().zipWithNext().all { (x, y) -> x != y })
    }

    @Test
    fun `results need a few seconds of ticks`() {
        val out = TimegrapherEngine().feed(watch(28_800, 0.0, 0.3, seconds = 4.0))
        assertNull(out[100].analysis) // 2 s
        assertNotNull(out.last().analysis)
    }

    @Test
    fun `a gap in the stream starts over`() {
        val engine = TimegrapherEngine()
        val signal = watch(28_800, 0.0, 0.3, seconds = 6.0)
        engine.feed(signal)
        val after = engine.process(signal.copyOfRange(0, frame), rate, 60_000_000_000L)!!
        assertTrue(after.interrupted)
        assertNull(after.analysis)
        assertEquals(0, after.beatsHeard)
    }
}
