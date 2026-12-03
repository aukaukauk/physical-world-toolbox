package dev.toolbox.feature.sound

import dev.toolbox.core.source.audio.MicAudioSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sin
import kotlin.random.Random

/** 声级计的纯计算。整条分析链（A 计权、时间计权、统计、静音、削波）见 [SoundAnalyzerTest]。 */
class SoundMathTest {

    private fun sine(freq: Double, amplitude: Double, n: Int, rate: Int = 48_000, phase: Double = 0.3) =
        FloatArray(n) { (amplitude * sin(2 * PI * freq * it / rate + phase)).toFloat() }

    // ---- 电平 ----

    @Test
    fun rmsOfConstantAndSine() {
        assertEquals(0.5f, SoundMath.rms(FloatArray(100) { 0.5f }), 1e-6f)
        assertEquals(0f, SoundMath.rms(FloatArray(0)), 0f)
        // 整数个周期的正弦，均方根 = A / √2
        assertEquals(0.7071f, SoundMath.rms(sine(1000.0, 1.0, 48_000)), 1e-3f)
    }

    @Test
    fun dbfsReferencePoints() {
        assertEquals(0f, SoundMath.rmsToDbfs(1f), 1e-4f)
        assertEquals(-6.0206f, SoundMath.rmsToDbfs(0.5f), 1e-3f)
        assertEquals(-20f, SoundMath.rmsToDbfs(0.1f), 1e-3f)
        assertEquals(-3.0103f, SoundMath.meanSquareToDbfs(0.5), 1e-3f)
        // 满幅正弦是 −3 dBFS
        assertEquals(-3.01f, SoundMath.rmsToDbfs(SoundMath.rms(sine(1000.0, 1.0, 48_000))), 0.01f)
    }

    @Test
    fun silenceIsClampedNotInfinite() {
        assertEquals(SoundMath.MIN_DBFS, SoundMath.rmsToDbfs(0f), 0f)
        assertEquals(SoundMath.MIN_DBFS, SoundMath.meanSquareToDbfs(0.0), 0f)
        assertEquals(SoundMath.MIN_DBFS, SoundMath.rmsToDbfs(1e-9f), 0f)
    }

    @Test
    fun splOffsetMatchesCddSensitivity() {
        // CDD：90 dB SPL、1 kHz 时 16 位采样的均方根为 2500
        val dbfs = SoundMath.rmsToDbfs(2500f / 32768f)
        assertEquals(-22.35f, dbfs, 0.01f)
        assertEquals(90f, SoundMath.dbfsToApproxSpl(dbfs), 0.01f)
        assertEquals(112.35f, SoundMath.UNCALIBRATED_SPL_OFFSET_DB, 0.01f)
        assertEquals(20f * log10(32768f / 2500f) + 90f, SoundMath.UNCALIBRATED_SPL_OFFSET_DB, 0.01f)
    }

    @Test
    fun splOffsetFollowsTheActualAudioSource() {
        // CDD 5.4.2：语音识别，90 dB SPL → RMS 2500；CDD 5.11：未处理，94 dB SPL → RMS 520
        assertEquals(20f * log10(32768f / 2500f) + 90f, SoundMath.splOffset(MicAudioSource.VOICE_RECOGNITION), 0.01f)
        assertEquals(20f * log10(32768f / 520f) + 94f, SoundMath.splOffset(MicAudioSource.UNPROCESSED), 0.01f)
        // 同一个 −40 dBFS，两种音源下的近似声压级
        assertEquals(72.35f, SoundMath.dbfsToApproxSpl(-40f, SoundMath.splOffset(MicAudioSource.VOICE_RECOGNITION)), 0.01f)
        assertEquals(89.99f, SoundMath.dbfsToApproxSpl(-40f, SoundMath.splOffset(MicAudioSource.UNPROCESSED)), 0.01f)
    }

    @Test
    fun levelOffsetAddsTheUserCalibration() {
        assertEquals(SoundMath.splOffset(MicAudioSource.UNPROCESSED), SoundMath.levelOffset(MicAudioSource.UNPROCESSED), 0f)
        assertEquals(112.35f - 4.5f, SoundMath.levelOffset(MicAudioSource.VOICE_RECOGNITION, -4.5f), 0.01f)
    }

    @Test
    fun levelDbFromMeanSquare() {
        // 均方 0.01 → −20 dBFS
        assertEquals(-20f + 112.35f, SoundMath.levelDb(0.01, 112.35f), 1e-3f)
        assertTrue(SoundMath.levelDb(Double.NaN, 112.35f).isNaN())
        // 全 0 不是 −∞，而是下限
        assertEquals(SoundMath.MIN_DBFS + 112.35f, SoundMath.levelDb(0.0, 112.35f), 1e-3f)
    }

    // ---- 时间计权 ----

    @Test
    fun fastCoefficientGivesA125MsTimeConstant() {
        val alpha = SoundMath.timeWeightingCoefficient(48_000)
        assertEquals(1.0 - exp(-1.0 / 6000), alpha, 1e-15)
        // 阶跃：从 0 到 1，过 τ = 6000 个采样到达 1 − 1/e
        var e = 0.0
        repeat(6000) { e += alpha * (1.0 - e) }
        assertEquals(1.0 - exp(-1.0), e, 1e-9)
        // 衰减：每秒 10·log10(e)/τ = 34.7 dB
        repeat(48_000) { e += alpha * (0.0 - e) }
        assertEquals(-34.74, 10 * log10(e / (1.0 - exp(-1.0))), 0.01)
        assertEquals(1.0 - exp(-1.0 / (0.125 * 44_100)), SoundMath.timeWeightingCoefficient(44_100), 1e-15)
    }

    @Test
    fun emptyLowBandsDoNotRepeatTheirNeighbour() {
        val binHz = 48_000f / SoundMath.FFT_SIZE
        val edges = SoundMath.logBandEdges()
        // 功率随频率单调上升：相邻频段取到不同的值才对
        val power = DoubleArray(SoundMath.FFT_SIZE / 2) { it.toDouble() }
        val bands = SoundMath.aggregateBands(power, binHz, edges)
        // 第 1 段（约 25.6–32.8 Hz）里没有 bin，以前取「最近的 bin」和第 0 段取到同一个
        assertTrue(bands[1] != bands[0])
        for (i in 0 until 6) assertTrue("第 $i 段和第 ${i + 1} 段", bands[i + 1] > bands[i])
        // 插值：在 bin 2 和 bin 3 之间
        val position = kotlin.math.sqrt(edges[1] * edges[2]) / binHz
        assertEquals(position.toDouble(), bands[1], 1e-3)
    }

    @Test
    fun interpolatedPowerBetweenBins() {
        val power = doubleArrayOf(100.0, 1.0, 3.0, 5.0)
        assertEquals(2.0, SoundMath.interpolatedPower(power, 1.5f), 1e-9)
        assertEquals(1.0, SoundMath.interpolatedPower(power, 0.2f), 1e-9) // 不用直流
        assertEquals(5.0, SoundMath.interpolatedPower(power, 7f), 1e-9)
    }

    @Test
    fun litSegmentsFollowPrototypeScale() {
        assertEquals(0, SoundMath.litSegments(30f))
        assertEquals(0, SoundMath.litSegments(10f))
        assertEquals(24, SoundMath.litSegments(85f))
        assertEquals(24, SoundMath.litSegments(120f))
        assertEquals(12, SoundMath.litSegments(57.5f))
        // 原型的 46.2 dB：(46.2 − 30) / 55 × 24 = 7.07 → 7
        assertEquals(7, SoundMath.litSegments(46.2f))
    }

    @Test
    fun referenceBuckets() {
        assertEquals(0, SoundMath.referenceBucket(25f))
        assertEquals(1, SoundMath.referenceBucket(35f))
        assertEquals(2, SoundMath.referenceBucket(46f))
        assertEquals(3, SoundMath.referenceBucket(60f))
        assertEquals(4, SoundMath.referenceBucket(70f))
        assertEquals(5, SoundMath.referenceBucket(95f))
    }

    // ---- 统计 ----

    @Test
    fun leqIsEnergyAverageNotArithmetic() {
        val stats = LevelStatistics()
        assertTrue(stats.isEmpty)
        assertTrue(stats.leqMeanSquare.isNaN())
        assertTrue(stats.minMeanSquare.isNaN() && stats.maxMeanSquare.isNaN())
        // −40 dBFS 和 −20 dBFS 各 1 秒
        stats.add(sumOfSquares = 1e-4 * 48_000, samples = 48_000, fastMin = 1e-4, fastMax = 1e-4)
        stats.add(sumOfSquares = 1e-2 * 48_000, samples = 48_000, fastMin = 1e-2, fastMax = 1e-2)
        // 10·log10((10^−4 + 10^−2) / 2) = −22.97，不是 −30
        assertEquals(-22.97f, SoundMath.meanSquareToDbfs(stats.leqMeanSquare), 0.01f)
        assertEquals(1e-4, stats.minMeanSquare, 0.0)
        assertEquals(1e-2, stats.maxMeanSquare, 0.0)
    }

    @Test
    fun leqWeighsFramesByTheirLength() {
        val stats = LevelStatistics()
        // 3 秒 −40 dBFS、1 秒 −20 dBFS：(3·10^−4 + 10^−2) / 4
        stats.add(1e-4 * 3 * 48_000, 3 * 48_000, 1e-4, 1e-4)
        stats.add(1e-2 * 48_000, 48_000, 1e-2, 1e-2)
        assertEquals(10 * log10((3e-4 + 1e-2) / 4), SoundMath.meanSquareToDbfs(stats.leqMeanSquare).toDouble(), 1e-3)
        // 空帧不算
        stats.add(0.0, 0, 0.0, 0.0)
        assertEquals(1e-4, stats.minMeanSquare, 0.0)
        // 起步中的帧：只计入平均，不碰最小 / 最大
        stats.add(1e-6 * 960, 960, Double.NaN, Double.NaN)
        assertEquals(1e-4, stats.minMeanSquare, 0.0)
        assertEquals(1e-2, stats.maxMeanSquare, 0.0)
    }

    @Test
    fun leqOfConstantLevelIsThatLevel() {
        val stats = LevelStatistics()
        // 一小时的 20 ms 帧：逐帧累加不丢精度
        repeat(180_000) { stats.add(0.0025 * 960, 960, 0.0025, 0.0025) }
        assertEquals(0.0025, stats.leqMeanSquare, 1e-12)
    }

    // ---- 削波 ----

    @Test
    fun clippingDetection() {
        assertFalse(SoundMath.isClipping(sine(1000.0, 0.5, 1000)))
        assertFalse(SoundMath.isClipping(sine(1000.0, 0.98, 4800)))
        assertTrue(SoundMath.isClipping(floatArrayOf(0f, 0.2f, -0.995f, 0.1f)))
        assertTrue(SoundMath.isClipping(floatArrayOf(32767 / 32768f)))
        assertTrue(SoundMath.isClipping(floatArrayOf(-1f)))
        assertFalse(SoundMath.isClipping(FloatArray(0)))
    }

    // ---- 窗和 FFT ----

    @Test
    fun hannWindowShape() {
        val w = SoundMath.hannWindow(9)
        assertEquals(0f, w[0], 1e-6f)
        assertEquals(0f, w[8], 1e-6f)
        assertEquals(1f, w[4], 1e-6f)
        assertEquals(0.5f, w[2], 1e-6f)
        for (i in 0 until 9) assertEquals(w[i], w[8 - i], 1e-6f)
        // 4096 点：平均值约 0.5（相干增益），平方的平均约 0.375
        val big = SoundMath.hannWindow(4096)
        assertEquals(0.5, big.average(), 1e-3)
        assertEquals(0.375, big.map { it.toDouble() * it }.average(), 1e-3)
    }

    @Test
    fun fftMatchesNaiveDft() {
        val n = 32
        val rnd = Random(1)
        val x = DoubleArray(n) { rnd.nextDouble(-1.0, 1.0) }
        val re = x.copyOf()
        val im = DoubleArray(n)
        Fft(n).transform(re, im)
        for (k in 0 until n) {
            var sr = 0.0
            var si = 0.0
            for (t in 0 until n) {
                sr += x[t] * cos(2 * PI * k * t / n)
                si -= x[t] * sin(2 * PI * k * t / n)
            }
            assertEquals("re[$k]", sr, re[k], 1e-9)
            assertEquals("im[$k]", si, im[k], 1e-9)
        }
    }

    @Test
    fun fftOfImpulseIsFlat() {
        val re = DoubleArray(16).also { it[0] = 1.0 }
        val im = DoubleArray(16)
        Fft(16).transform(re, im)
        assertArrayEquals(DoubleArray(16) { 1.0 }, re, 1e-12)
        assertArrayEquals(DoubleArray(16), im, 1e-12)
    }

    @Test(expected = IllegalArgumentException::class)
    fun fftRejectsNonPowerOfTwo() {
        Fft(1000)
    }

    @Test
    fun knownSinesPeakInTheRightBin() {
        val spectrum = PowerSpectrum(4096)
        val binHz = 48_000.0 / 4096
        for (freq in listOf(100.0, 440.0, 1000.0, 3150.0, 8000.0, 15_000.0)) {
            val power = spectrum.compute(sine(freq, 0.5, 4096))
            val peak = SoundMath.argMax(power)
            assertEquals("$freq Hz 的峰值 bin", Math.round(freq / binHz).toInt(), peak)
            val interpolated = SoundMath.interpolatedPeakHz(power, peak, binHz.toFloat())
            assertEquals("$freq Hz 插值后的频率", freq, interpolated.toDouble(), 2.0)
        }
    }

    @Test
    fun powerSpectrumSumsToMeanSquare() {
        // 幅度 0.5 的正弦，均方 0.125；主瓣之外几乎为 0
        val power = PowerSpectrum(4096).compute(sine(1000.0, 0.5, 4096))
        assertEquals(0.125, power.sum(), 0.125 * 0.02)
    }

    // ---- 频段 ----

    @Test
    fun bandEdgesAreLogSpaced() {
        val edges = SoundMath.logBandEdges()
        assertEquals(29, edges.size)
        assertEquals(20f, edges.first(), 1e-3f)
        assertEquals(20_000f, edges.last(), 1f)
        val ratio = edges[1] / edges[0]
        for (i in 1 until edges.size) assertEquals(ratio, edges[i] / edges[i - 1], 1e-3f)
        // 20 Hz、200 Hz、2 kHz、20 kHz 恰好落在 0、1/3、2/3、1 处（坐标轴刻度的位置）
        assertEquals(200f, SoundMath.logBandEdges(3)[1], 0.01f)
        assertEquals(2000f, SoundMath.logBandEdges(3)[2], 0.1f)
    }

    @Test
    fun aggregationSumsBinsAndFillsEmptyLowBands() {
        val binHz = 48_000f / 4096
        val power = DoubleArray(2048) { 1.0 }
        val bands = SoundMath.aggregateBands(power, binHz, SoundMath.logBandEdges())
        assertEquals(28, bands.size)
        // 每段至少有一个 bin（没有的在相邻 bin 之间插值），所以都 ≥ 1
        bands.forEach { assertTrue(it >= 1.0) }
        // 白噪声：高频段 bin 多，能量大
        assertTrue(bands.last() > bands.first() * 50)
        // 总和不超过所有 bin（空段借用的 bin 除外，低频只有几个）
        assertTrue(bands.sum() <= power.sum() + 10)
    }

    @Test
    fun sinePeaksInItsBand() {
        val edges = SoundMath.logBandEdges()
        val binHz = 48_000f / 4096
        val spectrum = PowerSpectrum(4096)
        for (freq in listOf(250.0, 1000.0, 4000.0, 12_000.0)) {
            val power = spectrum.compute(sine(freq, 0.3, 4096))
            val bands = SoundMath.aggregateBands(power, binHz, edges)
            val peak = SoundMath.argMax(bands)
            assertTrue("$freq Hz 在第 $peak 段 [${edges[peak]}, ${edges[peak + 1]})", freq >= edges[peak] && freq < edges[peak + 1])
            val hz = SoundMath.peakFrequencyInBand(power, binHz, edges[peak], edges[peak + 1])
            assertEquals(freq, hz.toDouble(), 2.0)
        }
    }

    @Test
    fun bandHeightRange() {
        assertEquals(0f, SoundMath.bandHeight(0.0), 0f)
        assertEquals(1f, SoundMath.bandHeight(1.0), 0f)
        // −60 dBFS 在 −100..−20 的正中
        assertEquals(0.5f, SoundMath.bandHeight(1e-6), 1e-3f)
    }

    // ---- 数字静音 ----

    @Test
    fun noSignalThreshold() {
        assertFalse(SoundMath.hasSignal(0.0))
        assertFalse(SoundMath.hasSignal(1e-12))
        // 16 位上一个 LSB 的噪声约 −90 dBFS，算有信号
        val lsb = 1.0 / 32768
        assertTrue(SoundMath.hasSignal(lsb * lsb))
        assertTrue(SoundMath.hasSignal(0.01))
    }
}
