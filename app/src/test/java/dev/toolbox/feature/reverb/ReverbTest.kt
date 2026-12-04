package dev.toolbox.feature.reverb

import dev.toolbox.feature.actimer.emulatorLikeMic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow
import kotlin.random.Random

/** 混响时间：已知 RT60 的指数衰减噪声，加上环境噪声，看 T20 / T30 / EDT。 */
class ReverbTest {

    private val rate = 48_000
    private val frame = 960

    /**
     * 合成一次冲击声的录音：全程有标准差 [noiseSigma] 的环境噪声；[onsetSeconds] 起是幅度按 RT60 = [rt60] 衰减的白噪声
     * （能量每 [rt60] 秒掉 60 dB），起始标准差约 0.29。
     */
    private fun impulse(
        rt60: Double,
        rangeDb: Double = 50.0,
        onsetSeconds: Double = 0.8,
        totalSeconds: Double = onsetSeconds + 1.5 * rt60 + 1.0,
        seed: Int = 5,
        secondHitSeconds: Double? = null,
    ): FloatArray {
        val r = Random(seed)
        val start = 0.29
        val noiseSigma = start * 10.0.pow(-rangeDb / 20)
        val onset = (onsetSeconds * rate).toInt()
        val hit2 = secondHitSeconds?.let { ((onsetSeconds + it) * rate).toInt() }
        return FloatArray((totalSeconds * rate).toInt()) { n ->
            var v = r.nextDouble(-1.0, 1.0) * noiseSigma * 1.732
            if (n >= onset) v += r.nextDouble(-1.0, 1.0) * start * 1.732 * 10.0.pow(-3.0 * (n - onset) / rate / rt60)
            if (hit2 != null && n >= hit2) v += r.nextDouble(-1.0, 1.0) * start * 1.732 * 10.0.pow(-3.0 * (n - hit2) / rate / rt60)
            v.toFloat()
        }
    }

    private fun ReverbEngine.feed(signal: FloatArray, gapAtSeconds: Double? = null): List<ReverbSnapshot> {
        val out = ArrayList<ReverbSnapshot>()
        var i = 0
        var k = 0
        while (i + frame <= signal.size) {
            val gap = if (gapAtSeconds != null && i >= gapAtSeconds * rate) 1_000_000_000L else 0L
            process(signal.copyOfRange(i, i + frame), rate, 1_000_000_000L + (k + 1) * 20_000_000L + gap)?.let(out::add)
            i += frame
            k++
        }
        return out
    }

    private fun measure(signal: FloatArray): ReverbResult {
        val outcome = ReverbEngine().feed(signal).last().outcome
        assertTrue("应当成功：$outcome", outcome is ReverbOutcome.Success)
        return (outcome as ReverbOutcome.Success).result
    }

    @Test
    fun `T20 and T30 recover the RT60 of an exponentially decaying noise`() {
        for (rt in listOf(0.3, 0.8, 2.0)) {
            val result = measure(impulse(rt))
            assertEquals("T20 @ $rt", rt, result.t20!!, rt * 0.05)
            assertEquals("T30 @ $rt", rt, result.t30!!, rt * 0.05)
            assertEquals("EDT @ $rt", rt, result.edt!!, rt * 0.12)
            assertEquals(rt, result.rt60!!, rt * 0.05)
            assertEquals(50.0, result.dynamicRangeDb, 3.0)
            assertFalse(result.curved)
            assertFalse(result.clipped)
        }
    }

    @Test
    fun `a short decay in a dead room still works`() {
        // 衰减只有 150 ms 时，一次冲击里随机起伏的影响有 ±10% 左右（真实房间也一样），所以看几次的平均，
        // 每一次只要求在 ±15% 内
        val t20s = (1..8).map { seed -> measure(impulse(0.15, seed = seed)).t20!! }
        t20s.forEach { assertEquals(0.15, it, 0.15 * 0.15) }
        assertEquals(0.15, t20s.average(), 0.15 * 0.04)
    }

    @Test
    fun `with only 30 dB of range T20 and T30 are left out instead of guessed`() {
        val result = measure(impulse(0.6, rangeDb = 30.0))
        assertNull(result.t20)
        assertNull(result.t30)
        assertNull(result.rt60)
        assertEquals(0.6, result.edt!!, 0.6 * 0.15)
    }

    @Test
    fun `with 40 dB T20 is there but T30 is not`() {
        val result = measure(impulse(0.6, rangeDb = 40.0))
        assertEquals(0.6, result.t20!!, 0.6 * 0.06)
        assertNull(result.t30)
    }

    @Test
    fun `the decay curve starts at 0 dB and falls`() {
        val result = measure(impulse(0.5))
        val curve = result.curveDb
        assertTrue(curve.size > 30)
        assertTrue(curve.first() > -3f)
        // 0.25 s 处应当约 −30 dB
        assertEquals(-30f, curve[25], 4f)
        assertEquals(0.01, result.curveStepSeconds, 1e-12)
    }

    @Test
    fun `a second clap during the decay voids the measurement`() {
        val outcome = ReverbEngine().feed(impulse(0.8, secondHitSeconds = 0.4)).last().outcome
        assertEquals(ReverbOutcome.Failure(ReverbFailure.INTERFERED), outcome)
    }

    @Test
    fun `nothing happens before the ambient noise is learned or without a sound`() {
        val quiet = impulse(0.5, onsetSeconds = 10.0, totalSeconds = 2.0)
        val out = ReverbEngine().feed(quiet)
        assertEquals(ReverbPhase.CALIBRATING, out.first().phase)
        assertEquals(ReverbPhase.ARMED, out.last().phase)
        assertNull(out.last().outcome)
    }

    @Test
    fun `a gap while capturing restarts and says so`() {
        val out = ReverbEngine().feed(impulse(1.0), gapAtSeconds = 1.0)
        assertTrue(out.any { it.interrupted })
        assertTrue(out.none { it.outcome != null })
    }

    @Test
    fun `digital silence is reported and never triggers`() {
        val out = ReverbEngine().feed(FloatArray(rate * 2))
        assertTrue(out.last().noSignal)
        // 全是 0 的块不算听过环境声
        assertEquals(ReverbPhase.CALIBRATING, out.last().phase)
    }

    @Test
    fun `a stream that starts with zeros and then has only quantisation noise never triggers`() {
        // 模拟器的麦克风：开头一段 0，之后是量化噪声，中间偶尔夹一小段 0
        val out = ReverbEngine().feed(emulatorLikeMic(rate * 6))
        assertTrue(out.none { it.phase == ReverbPhase.CAPTURING || it.outcome != null })
        assertEquals(ReverbPhase.ARMED, out.last().phase)
        assertFalse(out.last().noSignal)
        // 同样的底噪上，一声拍手照常量出来
        val signal = emulatorLikeMic(rate * 3)
        val clap = impulse(0.4, rangeDb = 200.0, onsetSeconds = 1.0, totalSeconds = 3.0)
        for (i in signal.indices) signal[i] += clap[i]
        val result = measure(signal)
        assertEquals(0.4, result.t20!!, 0.4 * 0.08)
    }

    @Test
    fun `analysis on an ideal decay is exact and rejects a too quiet one`() {
        val bin = 0.0005
        val rt = 1.2
        val noise = 1e-9
        val energy = DoubleArray(8_000) { i ->
            val t = (i - 100) * bin
            (if (t >= 0) 1e-3 * 10.0.pow(-6.0 * t / rt) else 0.0) + noise
        }
        val ok = ReverbMath.analyze(energy, energy.size, bin, noise)
        assertTrue(ok is ReverbOutcome.Success)
        val r = (ok as ReverbOutcome.Success).result
        assertEquals(rt, r.t20!!, rt * 0.01)
        assertEquals(rt, r.t30!!, rt * 0.01)
        assertEquals(rt, r.edt!!, rt * 0.02)
        assertNotNull(r.t20Linearity)
        assertTrue(r.t20Linearity!! > 0.999)

        val quiet = DoubleArray(4_000) { i -> (if (i >= 100) 1e-8 * 10.0.pow(-6.0 * (i - 100) * bin / rt) else 0.0) + noise }
        assertEquals(ReverbOutcome.Failure(ReverbFailure.TOO_QUIET), ReverbMath.analyze(quiet, quiet.size, bin, noise))
    }
}
