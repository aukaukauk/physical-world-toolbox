package dev.toolbox.feature.vibration

import dev.toolbox.feature.sound.PowerSpectrum
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class VibrationMathTest {

    @Test
    fun `measured rate from timestamps`() {
        val t = LongArray(201) { it * 5_000_000L }
        assertEquals(200.0, VibrationMath.measuredRateHz(t, 0, t.size)!!, 1e-9)
        assertEquals(200.0, VibrationMath.measuredRateHz(t, 100, 50)!!, 1e-9)
        assertNull(VibrationMath.measuredRateHz(t, 0, 1))
        assertNull(VibrationMath.measuredRateHz(LongArray(3) { 7L }, 0, 3))
    }

    @Test
    fun `fft size is the power of two nearest to two and a half seconds`() {
        assertEquals(512, VibrationMath.fftSizeFor(200.0))
        assertEquals(1024, VibrationMath.fftSizeFor(400.0))
        assertEquals(256, VibrationMath.fftSizeFor(100.0))
        assertEquals(VibrationMath.MIN_FFT, VibrationMath.fftSizeFor(5.0))
        assertEquals(VibrationMath.MAX_FFT, VibrationMath.fftSizeFor(10_000.0))
    }

    @Test
    fun `linear resampling onto an even grid`() {
        // 不等间隔的读数：v = 2t（t 单位毫秒），插值到每 1 ms 一个点
        val t = longArrayOf(0, 1_500_000, 2_000_000, 4_000_000, 5_000_000)
        val v = FloatArray(t.size) { (t[it] / 1e6 * 2).toFloat() }
        val out = FloatArray(6)
        VibrationMath.resample(t, v, 0, t.size, 0L, 1e6, out)
        assertArrayEquals(floatArrayOf(0f, 2f, 4f, 6f, 8f, 10f), out, 1e-5f)
        // 区间外取端点
        val outside = FloatArray(3)
        VibrationMath.resample(t, v, 1, 3, 0L, 2.5e6, outside)
        assertArrayEquals(floatArrayOf(3f, 5f, 8f), outside, 1e-5f)
    }

    @Test
    fun `remove mean`() {
        val x = floatArrayOf(9f, 10f, 11f)
        assertEquals(10f, VibrationMath.removeMean(x), 0f)
        assertArrayEquals(floatArrayOf(-1f, 0f, 1f), x, 0f)
    }

    @Test
    fun `dominant frequency of an even sine is found between bins`() {
        val n = 512
        val rate = 200.0
        val f0 = 37.3
        val ps = PowerSpectrum(n)
        val x = FloatArray(n) { (0.05 * sin(2 * PI * f0 * it / rate)).toFloat() }
        val power = ps.compute(x)
        val f = VibrationMath.dominantFrequency(power, rate / n)
        assertNotNull(f)
        // bin 宽 0.39 Hz，插值后误差远小于半个 bin
        assertEquals(f0, f!!, 0.05)
    }

    @Test
    fun `no dominant frequency in white noise`() {
        // 和分析器一样，三个轴的功率谱相加
        val n = 512
        val ps = PowerSpectrum(n)
        for (seed in 1..20) {
            val random = Random(seed)
            val sum = DoubleArray(n / 2)
            repeat(3) {
                val x = FloatArray(n) { (random.nextDouble() - 0.5).toFloat() * 0.01f }
                val p = ps.compute(x)
                for (k in sum.indices) sum[k] += p[k]
            }
            assertNull("seed $seed", VibrationMath.dominantFrequency(sum, 200.0 / n))
        }
    }

    @Test
    fun `dynamic rms and peak ignore gravity`() {
        val g = VibrationMath.STANDARD_GRAVITY.toFloat()
        // z 轴在 1 g 上下 ±0.1 g 方波：RMS 0.1 g，峰值 0.1 g
        val z = FloatArray(100) { if (it % 2 == 0) 1.1f * g else 0.9f * g }
        val zeros = FloatArray(100)
        val (rms, peak) = VibrationMath.dynamicRmsAndPeak(zeros, zeros, z, 0, 100)
        assertEquals(0.1, rms, 1e-6)
        assertEquals(0.1, peak, 1e-6)
    }

    @Test
    fun `low frequency sway below the search range is ignored`() {
        val n = 512
        val rate = 200.0
        // 1 Hz 的大幅晃动 + 25 Hz 的小振动：主频取 25 Hz
        val x = FloatArray(n) { (0.3 * sin(2 * PI * 1.0 * it / rate) + 0.02 * sin(2 * PI * 25.0 * it / rate)).toFloat() }
        val f = VibrationMath.dominantFrequency(PowerSpectrum(n).compute(x), rate / n)
        assertEquals(25.0, f!!, 0.1)
    }

    @Test
    fun `bars split zero to nyquist evenly`() {
        val power = DoubleArray(256)
        val binHz = 200.0 / 512
        val k = (49.6 / binHz).toInt()
        power[k] = 1e-3
        val bars = VibrationMath.bars(power, binHz, 100.0)
        assertEquals(VibrationMath.BARS, bars.size)
        val peak = bars.indices.maxBy { bars[it] }
        assertEquals(VibrationMath.barIndex(49.6, 100.0), peak)
        assertEquals(17, peak)
        // 空的柱子高度为 0
        assertEquals(0f, bars[0], 0f)
        assertEquals(0f, VibrationMath.heightOf(1e-12), 0f)
        assertEquals(1f, VibrationMath.heightOf(1.0), 0f)
    }

    @Test
    fun `analyzer measures the real rate from jittery timestamps and finds the vibration`() {
        val analyzer = VibrationAnalyzer()
        val random = Random(42)
        val f0 = 49.6
        val nominalStep = 1e9 / 197.0
        var t = 1_000_000_000L
        // 4 秒：时间戳抖动 ±25%，三个轴都有不同幅度的同频振动，再加重力
        repeat(800) {
            t += (nominalStep * (0.75 + 0.5 * random.nextDouble())).toLong()
            val s = t / 1e9
            val a = sin(2 * PI * f0 * s)
            analyzer.add(t, floatArrayOf((0.3 * a).toFloat(), (0.2 * a).toFloat(), (9.81 + 0.4 * a).toFloat()))
        }
        val result = analyzer.analyze()
        assertNotNull(result)
        result!!
        assertEquals(197.0, result.sampleRateHz, 2.0)
        assertEquals(result.sampleRateHz / 2, result.nyquistHz, 1e-9)
        val dominant = result.dominantHz
        assertNotNull(dominant)
        dominant!!
        assertEquals(f0, dominant, 0.15)
        assertEquals(2976.0, VibrationMath.rpm(dominant).toDouble(), 10.0)
        // 合成振幅 sqrt(0.3² + 0.2² + 0.4²) = 0.539 m/s² ≈ 0.055 g，RMS 是它的 1/√2
        assertEquals(0.0389, result.rmsG, 0.003)
        assertEquals(0.055, result.peakG, 0.004)
        assertEquals(VibrationMath.barIndex(dominant, result.nyquistHz), result.peakBar)
    }

    @Test
    fun `analysis is the same after the buffer has wrapped around`() {
        // 小的那个绕过好几圈，最旧的一条停在数组中间；大的一圈都没绕。窗口里的读数一样，结果就该一样
        val wrapped = VibrationAnalyzer(capacity = 700)
        val straight = VibrationAnalyzer()
        var t = 0L
        repeat(2_500) { i ->
            t += 5_000_000L + (i % 7 - 3) * 40_000L
            val s = t / 1e9
            val values = floatArrayOf(
                (0.3 * sin(2 * PI * 31.0 * s)).toFloat(),
                (0.2 * sin(2 * PI * 12.5 * s)).toFloat(),
                (9.81 + 0.5 * sin(2 * PI * 31.0 * s + 1)).toFloat(),
            )
            wrapped.add(t, values)
            straight.add(t, values)
        }
        val a = wrapped.analyze()!!
        val b = straight.analyze()!!
        assertEquals(b.sampleRateHz, a.sampleRateHz, 0.0)
        assertEquals(b.dominantHz!!, a.dominantHz!!, 0.0)
        assertEquals(b.rmsG, a.rmsG, 0.0)
        assertEquals(b.peakG, a.peakG, 0.0)
        assertArrayEquals(b.bars, a.bars, 0f)
    }

    @Test
    fun `analyzer waits for a full window and resets after a gap`() {
        val analyzer = VibrationAnalyzer()
        var progress = -1f
        var t = 0L
        repeat(100) {
            t += 5_000_000L
            analyzer.add(t, floatArrayOf(0f, 0f, 9.81f))
        }
        assertNull(analyzer.analyze { progress = it })
        assertTrue(progress in 0.1f..0.5f)
        // 静止：攒够以后有结果，但振动太弱，不报主频
        repeat(500) {
            t += 5_000_000L
            analyzer.add(t, floatArrayOf(0f, 0f, 9.81f))
        }
        val still = analyzer.analyze()!!
        assertTrue(still.tooWeak)
        assertNull(still.dominantHz)
        assertEquals(-1, still.peakBar)
        // 断开 1 秒：从头攒
        t += 1_000_000_000L
        repeat(10) {
            t += 5_000_000L
            analyzer.add(t, floatArrayOf(0f, 0f, 9.81f))
        }
        assertNull(analyzer.analyze())
    }
}
