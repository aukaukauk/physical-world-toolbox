package dev.toolbox.feature.pitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

/** 合成信号喂进 [PitchDetector]：纯音、带泛音的乐音、缺基频的音、噪声、静音。 */
class PitchDetectorTest {

    private val rate = 48_000
    private val detector = PitchDetector()
    private val n = PitchDetector.DEFAULT_WINDOW

    /** 若干个谐波之和：[amplitudes] 第 k 个是第 k+1 次谐波的幅度，相位各不相同。 */
    private fun tone(f0: Double, amplitudes: DoubleArray, phase: Double = 0.3, sampleRate: Int = rate): FloatArray =
        FloatArray(n) { i ->
            var v = 0.0
            for (k in amplitudes.indices) {
                v += amplitudes[k] * sin(2 * PI * f0 * (k + 1) * i / sampleRate + phase * (k + 1) * 1.7)
            }
            v.toFloat()
        }

    private fun sine(f: Double, amplitude: Double = 0.5, phase: Double = 0.0) = tone(f, doubleArrayOf(amplitude), phase)

    private fun cents(measured: Double, expected: Double) = 1200 * ln(measured / expected) / ln(2.0)

    private fun assertPitch(expectedHz: Double, samples: FloatArray, toleranceCents: Double, sampleRate: Int = rate): PitchEstimate {
        val e = detector.detect(samples, sampleRate)
        assertNotNull("应该测到 $expectedHz Hz", e)
        val c = cents(e!!.frequencyHz, expectedHz)
        assertTrue("$expectedHz Hz 测成 ${e.frequencyHz} Hz（${"%.2f".format(c)} 音分）", abs(c) <= toleranceCents)
        return e
    }

    @Test
    fun `pure sines are within one cent across the range`() {
        for (f in doubleArrayOf(32.7, 55.0, 82.41, 110.0, 196.0, 261.63, 440.0, 466.16, 1000.0, 1760.0, 3135.96, 3951.07)) {
            val e = assertPitch(f, sine(f), toleranceCents = 1.0)
            assertTrue("纯音的清晰度应接近 1：${e.clarity}", e.clarity > 0.95f)
        }
    }

    @Test
    fun `phase does not matter`() {
        for (p in doubleArrayOf(0.0, 0.7, 1.9, 3.0, 5.5)) assertPitch(220.0, sine(220.0, phase = p), toleranceCents = 1.0)
    }

    @Test
    fun `quiet signals give the same pitch because nsdf ignores level`() {
        assertPitch(330.0, sine(330.0, amplitude = 0.001), toleranceCents = 1.0)
    }

    @Test
    fun `harmonic rich tones are not mistaken for an octave`() {
        // 锯齿波样的音：10 个谐波，幅度 1/k
        val saw = DoubleArray(10) { 0.3 / (it + 1) }
        for (f in doubleArrayOf(82.41, 110.0, 196.0, 440.0, 880.0)) {
            val e = assertPitch(f, tone(f, saw), toleranceCents = 2.0)
            assertTrue(e.clarity > 0.9f)
        }
        // 二次谐波比基频强三倍（很多人声、木管）
        assertPitch(146.83, tone(146.83, doubleArrayOf(0.1, 0.3, 0.15, 0.05)), toleranceCents = 2.0)
    }

    @Test
    fun `missing fundamental still gives the fundamental`() {
        // 只有 2、3、4 次谐波（电话里的男声）：周期仍是 1/f0，人耳听到的也是 f0
        assertPitch(100.0, tone(100.0, doubleArrayOf(0.0, 0.3, 0.3, 0.3)), toleranceCents = 2.0)
    }

    @Test
    fun `tone with moderate noise is still found`() {
        val random = Random(7)
        val clean = tone(392.0, doubleArrayOf(0.3, 0.15, 0.08))
        val noisy = FloatArray(n) { clean[it] + (random.nextFloat() - 0.5f) * 0.1f }
        val e = assertPitch(392.0, noisy, toleranceCents = 3.0)
        assertTrue(e.clarity > PitchAnalyzer.MIN_CLARITY)
    }

    @Test
    fun `white noise has low clarity`() {
        val random = Random(42)
        val noise = FloatArray(n) { (random.nextFloat() - 0.5f) * 0.5f }
        val e = detector.detect(noise, rate)
        assertTrue("噪声的清晰度应该很低：${e?.clarity}", e == null || e.clarity < 0.5f)
    }

    @Test
    fun `silence and dc have no pitch`() {
        assertNull(detector.detect(FloatArray(n), rate))
        assertNull(detector.detect(FloatArray(n) { 0.25f }, rate))
    }

    @Test
    fun `out of range frequencies are rejected`() {
        // 8 kHz 的纯音：周期只有 6 个采样，在范围之外；不能说成低一个八度的 4 kHz
        assertNull(detector.detect(sine(8000.0), rate))
        // 15 Hz：周期比最长的滞后还长
        val low = detector.detect(sine(15.0), rate)
        assertTrue(low == null || low.frequencyHz >= PitchDetector.MIN_HZ)
    }

    @Test
    fun `works at 44_1 kHz`() {
        val r = 44_100
        val samples = FloatArray(n) { (0.5 * sin(2 * PI * 440.0 * it / r)).toFloat() }
        assertPitch(440.0, samples, toleranceCents = 1.0, sampleRate = r)
    }

    @Test
    fun `peak picking takes the first peak close to the highest`() {
        // 0 起的第一段正值跳过；关键极大值在 10（0.95）、20（0.97）：取 10
        val nsdf = DoubleArray(32) { -0.2 }
        nsdf[0] = 1.0
        nsdf[1] = 0.5
        for (i in 8..12) nsdf[i] = 0.95 - abs(i - 10) * 0.1
        for (i in 18..22) nsdf[i] = 0.97 - abs(i - 20) * 0.1
        assertEquals(10, PitchDetector.pickPeak(nsdf, minLag = 2, maxLag = 30))
        // 选中的峰短于最小滞后：音高超出上限，不退到两倍周期
        assertNull(PitchDetector.pickPeak(nsdf, minLag = 15, maxLag = 30))
        // 第一个峰太低（低于 0.9 × 最高）：取第二个
        for (i in 8..12) nsdf[i] = 0.6 - abs(i - 10) * 0.1
        assertEquals(20, PitchDetector.pickPeak(nsdf, minLag = 2, maxLag = 30))
        assertEquals(20, PitchDetector.pickPeak(nsdf, minLag = 15, maxLag = 30))
        // 贴着最大滞后的值不是峰
        assertNull(PitchDetector.pickPeak(nsdf, minLag = 2, maxLag = 9))
        // 没有正值区间
        assertNull(PitchDetector.pickPeak(DoubleArray(32) { if (it == 0) 1.0 else -0.1 }, 2, 30))
    }
}
