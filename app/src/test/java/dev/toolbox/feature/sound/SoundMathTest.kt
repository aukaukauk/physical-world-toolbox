package dev.toolbox.feature.sound

import dev.toolbox.core.source.audio.MicAudioSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.random.Random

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
    fun analyzerUsesTheFramesAudioSource() {
        val tone = sine(1000.0, 0.1, 6000) // −23.01 dBFS
        val vr = SoundAnalyzer().process(tone, 48_000, MicAudioSource.VOICE_RECOGNITION)!!
        val un = SoundAnalyzer().process(tone, 48_000, MicAudioSource.UNPROCESSED)!!
        assertEquals(-23.01f + 112.35f, vr.levelDb!!, 0.05f)
        assertEquals(-23.01f + 129.99f, un.levelDb!!, 0.05f)
    }

    @Test
    fun switchingSourceRestartsStatistics() {
        val analyzer = SoundAnalyzer()
        analyzer.process(sine(1000.0, 0.1, 6000), 48_000, MicAudioSource.UNPROCESSED)!!
        val m = analyzer.process(sine(1000.0, 0.01, 6000), 48_000, MicAudioSource.VOICE_RECOGNITION)!!
        // 不同音源的读数不混在一起统计
        assertEquals(m.levelDb!!, m.minDb, 1e-3f)
        assertEquals(m.levelDb!!, m.maxDb, 1e-3f)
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
        assertTrue(stats.leqDb.isNaN())
        stats.add(40f)
        stats.add(60f)
        // 10·log10((10^4 + 10^6) / 2) = 57.03，不是 50
        assertEquals(57.03f, stats.leqDb, 0.01f)
        assertEquals(40f, stats.minDb, 0f)
        assertEquals(60f, stats.maxDb, 0f)
    }

    @Test
    fun leqOfConstantLevelIsThatLevel() {
        val stats = LevelStatistics()
        repeat(100) { stats.add(63.5f) }
        assertEquals(63.5f, stats.leqDb, 1e-3f)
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

    // ---- 整条分析链 ----

    @Test
    fun analyzerProducesOneMeasurementPer125Ms() {
        val analyzer = SoundAnalyzer()
        val signal = sine(1000.0, 0.1, 48_000)
        var count = 0
        var last: SoundMeasurement? = null
        for (start in 0 until 48_000 step 960) {
            analyzer.process(signal.copyOfRange(start, start + 960), 48_000)?.let {
                count++
                last = it
            }
        }
        assertEquals(8, count)
        val m = assertNotNullAndGet(last)
        // 幅度 0.1 → 均方根 0.0707 → −23.01 dBFS → 89.3 dB
        assertEquals(-23.01f + SoundMath.UNCALIBRATED_SPL_OFFSET_DB, m.levelDb!!, 0.05f)
        assertEquals(m.levelDb!!, m.leqDb, 0.05f)
        assertFalse(m.clipping)
        assertEquals(1000f, m.spectrum.peakHz!!, 3f)
        val edges = SoundMath.logBandEdges()
        assertTrue(1000f >= edges[m.spectrum.peakIndex] && 1000f < edges[m.spectrum.peakIndex + 1])
    }

    @Test
    fun analyzerSilenceHasNoPeak() {
        val analyzer = SoundAnalyzer()
        var last: SoundMeasurement? = null
        repeat(10) { analyzer.process(FloatArray(960), 48_000)?.let { last = it } }
        val m = assertNotNullAndGet(last)
        assertNull(m.spectrum.peakHz)
        assertEquals(-1, m.spectrum.peakIndex)
        // 数字静音不给读数（不是 −7.7 dB 这种假值），统计里也没有它
        assertNull(m.levelDb)
        assertTrue(m.noSignal)
        assertTrue(m.minDb.isNaN() && m.leqDb.isNaN() && m.maxDb.isNaN())
    }

    @Test
    fun noSignalThreshold() {
        assertFalse(SoundMath.hasSignal(0.0))
        assertFalse(SoundMath.hasSignal(1e-12))
        // 16 位上一个 LSB 的噪声约 −90 dBFS，算有信号
        val lsb = 1.0 / 32768
        assertTrue(SoundMath.hasSignal(lsb * lsb))
        assertTrue(SoundMath.hasSignal(0.01))
    }

    @Test
    fun silentWindowsAreLeftOutOfStatisticsAndSpectrum() {
        val analyzer = SoundAnalyzer()
        val first = analyzer.process(sine(1000.0, 0.1, 6000), 48_000)!!
        val silent = analyzer.process(FloatArray(6000), 48_000)!!
        assertNull(silent.levelDb)
        // 统计停在有信号的那一段，没有被静音拉低
        assertEquals(first.levelDb!!, silent.minDb, 1e-3f)
        assertEquals(first.levelDb!!, silent.leqDb, 1e-3f)
        assertEquals(first.levelDb!!, silent.maxDb, 1e-3f)
        assertNull(silent.spectrum.peakHz)
        assertTrue(silent.spectrum.heights.all { it == 0f })
        // 信号回来后频谱只用有效采样，峰值准确
        val back = analyzer.process(sine(2000.0, 0.1, 6000), 48_000)!!
        assertEquals(2000f, back.spectrum.peakHz!!, 3f)
        assertEquals(first.levelDb!!, back.leqDb, 0.05f)
    }

    @Test
    fun signalAfterSilenceStartsStatistics() {
        val analyzer = SoundAnalyzer()
        repeat(3) { assertNull(analyzer.process(FloatArray(6000), 48_000)!!.levelDb) }
        val m = analyzer.process(sine(1000.0, 0.01, 6000), 48_000)!!
        assertEquals(m.levelDb!!, m.minDb, 1e-3f)
        assertEquals(m.levelDb!!, m.maxDb, 1e-3f)
    }

    @Test
    fun analyzerHoldsClippingForAboutOneSecond() {
        val analyzer = SoundAnalyzer()
        val window = 6000
        val loud = FloatArray(window) { if (it % 2 == 0) 1f else -1f }
        val quiet = sine(500.0, 0.1, window)
        assertTrue(analyzer.process(loud, 48_000)!!.clipping)
        val after = (1..10).map { analyzer.process(quiet, 48_000)!!.clipping }
        // 之后 7 段仍然提示，第 8 段起消失
        assertEquals(List(7) { true } + List(3) { false }, after)
    }

    @Test
    fun analyzerMinMaxLeqAcrossLevels() {
        val analyzer = SoundAnalyzer()
        val a = analyzer.process(sine(1000.0, 0.01, 6000), 48_000)!!
        val b = analyzer.process(sine(1000.0, 0.1, 6000), 48_000)!!
        assertEquals(a.levelDb!!, b.minDb, 1e-3f)
        assertEquals(b.levelDb!!, b.maxDb, 1e-3f)
        // 相差 20 dB 的两段：Leq 比大的低 2.97 dB
        assertEquals(b.levelDb!! - 2.97f, b.leqDb, 0.02f)
        assertTrue(abs(b.levelDb!! - a.levelDb!! - 20f) < 0.1f)
    }

    private fun <T> assertNotNullAndGet(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
