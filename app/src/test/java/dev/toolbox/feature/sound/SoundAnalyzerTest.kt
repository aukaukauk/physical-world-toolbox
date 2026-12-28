package dev.toolbox.feature.sound

import dev.toolbox.core.source.audio.MicAudioSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 整条分析链：合成信号喂进 [SoundAnalyzer]，看 dB(A) 读数、时间计权、统计、静音、削波和频谱。 */
class SoundAnalyzerTest {

    private val rate = 48_000
    private val frame = 960

    /** CDD 5.4.2 的参考点：1 kHz、90 dB SPL 时 16 位采样的均方根是 2500，即 −22.35 dBFS。 */
    private val cddRms = 2500.0 / 32768

    private fun rmsOf(dbfs: Double) = 10.0.pow(dbfs / 20)

    /**
     * 均方根为 [rms] 的正弦，从 0 相位开始（开头没有跳变，不激起滤波器的瞬态）。
     * [startSample] 让分几段生成的正弦相位连续。
     */
    private fun sine(freq: Double, rms: Double, seconds: Double, sampleRate: Int = rate, startSample: Int = 0, offset: Double = 0.0) =
        FloatArray((seconds * sampleRate).roundToInt()) {
            (offset + rms * sqrt(2.0) * sin(2 * PI * freq * (startSample + it) / sampleRate)).toFloat()
        }

    /** 按麦克风的帧长（20 ms）一帧帧喂进去，返回每帧的结果。 */
    private fun SoundAnalyzer.feed(
        signal: FloatArray,
        sampleRate: Int = rate,
        source: MicAudioSource = MicAudioSource.VOICE_RECOGNITION,
        frameSize: Int = sampleRate / 50,
    ): List<SoundMeasurement> {
        val out = ArrayList<SoundMeasurement>()
        var i = 0
        while (i < signal.size) {
            val end = min(signal.size, i + frameSize)
            process(signal.copyOfRange(i, end), sampleRate, source)?.let(out::add)
            i = end
        }
        return out
    }

    private fun level(m: SoundMeasurement): Float = assertNotNullAndGet(m.levelDb)

    // ---- A 计权读数 ----

    @Test
    fun oneKilohertzAtTheCddReferenceReads90DbA() {
        for (sampleRate in intArrayOf(48_000, 44_100)) {
            val m = SoundAnalyzer().feed(sine(1000.0, cddRms, 2.0, sampleRate), sampleRate).last()
            assertEquals("$sampleRate Hz 采样", 90.0f, level(m), 0.2f)
            assertEquals("$sampleRate Hz 采样的 LAeq", 90.0f, m.leqDb, 0.2f)
            // 实际上比 ±0.2 准得多
            assertEquals(90.0f, level(m), 0.03f)
        }
    }

    @Test
    fun lowFrequenciesAreAttenuatedLikeAWeighting() {
        // A(100 Hz) = −19.1 dB，A(50 Hz) = −30.2 dB
        for ((freq, expected) in listOf(100.0 to 70.9f, 50.0 to 59.8f)) {
            val m = SoundAnalyzer().feed(sine(freq, cddRms, 2.0)).last()
            assertEquals("$freq Hz", expected, level(m), 0.2f)
            assertEquals("$freq Hz 的 LAeq", expected, m.leqDb, 0.2f)
            assertEquals("$freq Hz 和公式", 90.0 + AWeightingFilter.analogDb(freq), m.leqDb.toDouble(), 0.05)
        }
    }

    @Test
    fun dcOffsetAddsNoLevel() {
        // −60 dBFS 的 1 kHz（52.35 dB(A)），叠加 0.01 的直流（−40 dBFS：不计权时会读成 72 dB）
        val clean = SoundAnalyzer().feed(sine(1000.0, rmsOf(-60.0), 1.0)).last()
        for (dc in doubleArrayOf(0.01, -0.2)) {
            val withDc = SoundAnalyzer().feed(sine(1000.0, rmsOf(-60.0), 1.0, offset = dc))
            assertEquals("直流 $dc", level(clean), level(withDc.last()), 0.02f)
            assertEquals("直流 $dc 的 LAeq", clean.leqDb, withDc.last().leqDb, 0.02f)
            // 开头也没有阶跃造成的尖峰：最大值就是读数
            assertEquals("直流 $dc 的最大值", level(clean), withDc.last().maxDb, 0.05f)
        }
        assertEquals(52.35f, level(clean), 0.05f)
    }

    @Test
    fun constantDcAloneIsNoSignal() {
        // 一串不变的数也是没有声音：不给读数，持续半秒后说明原因
        val out = SoundAnalyzer().feed(FloatArray(rate) { 0.01f })
        assertTrue(out.all { it.levelDb == null })
        assertTrue(out.last().noSignal)
        assertTrue(out.last().leqDb.isNaN())
    }

    @Test
    fun unprocessedSourceUsesItsOwnOffset() {
        // CDD 5.11：1 kHz、94 dB SPL → 均方根 520
        val m = SoundAnalyzer().feed(sine(1000.0, 520.0 / 32768, 1.0), source = MicAudioSource.UNPROCESSED).last()
        assertEquals(94.0f, level(m), 0.05f)
    }

    @Test
    fun analyzerUsesTheFramesAudioSource() {
        val tone = sine(1000.0, rmsOf(-23.01), 0.5)
        val vr = SoundAnalyzer().feed(tone, source = MicAudioSource.VOICE_RECOGNITION).last()
        val un = SoundAnalyzer().feed(tone, source = MicAudioSource.UNPROCESSED).last()
        assertEquals(-23.01f + 112.35f, level(vr), 0.05f)
        assertEquals(-23.01f + 129.99f, level(un), 0.05f)
    }

    @Test
    fun switchingSourceRestartsStatistics() {
        val analyzer = SoundAnalyzer()
        analyzer.feed(sine(1000.0, rmsOf(-20.0), 0.5), source = MicAudioSource.UNPROCESSED)
        val m = analyzer.feed(sine(1000.0, rmsOf(-40.0), 0.5), source = MicAudioSource.VOICE_RECOGNITION).last()
        // 不同音源的读数不混在一起统计
        assertEquals(level(m), m.minDb, 0.02f)
        assertEquals(level(m), m.maxDb, 0.02f)
        assertEquals(level(m), m.leqDb, 0.02f)
    }

    // ---- Fast 时间计权 ----

    @Test
    fun fastTimeWeightingRisesAndDecaysWithA125MsTimeConstant() {
        val analyzer = SoundAnalyzer()
        val quiet = rmsOf(-60.0)
        val loud = rmsOf(-20.0)
        val loudDb = -20f + 112.35f
        analyzer.feed(sine(1000.0, quiet, 1.0))
        var t = rate
        // 阶跃上升：τ = 125 ms 后到 1 − 1/e，即比终值低 1.99 dB
        val afterTau = analyzer.process(sine(1000.0, loud, 0.125, startSample = t), rate)!!
        t += rate / 8
        assertEquals(loudDb + 10 * log10(1 - exp(-1.0)).toFloat(), level(afterTau), 0.05f)
        val settled = analyzer.process(sine(1000.0, loud, 0.875, startSample = t), rate)!!
        t += rate * 7 / 8
        assertEquals(loudDb, level(settled), 0.02f)
        // 声音停下后按 34.7 dB/s 衰减：0.25 s 后低 8.7 dB，0.5 s 后低 17.4 dB
        val quarter = analyzer.process(sine(1000.0, quiet, 0.25, startSample = t), rate)!!
        t += rate / 4
        val half = analyzer.process(sine(1000.0, quiet, 0.25, startSample = t), rate)!!
        assertEquals(loudDb + 10 * log10(exp(-2.0) + 1e-4).toFloat(), level(quarter), 0.05f)
        assertEquals(loudDb + 10 * log10(exp(-4.0) + 1e-4).toFloat(), level(half), 0.05f)
        // 相隔 0.25 s 降了约 8.7 dB（34.7 dB/s，末尾被安静段的 −60 dBFS 托住一点）
        assertEquals(10 * log10((exp(-2.0) + 1e-4) / (exp(-4.0) + 1e-4)).toFloat(), level(quarter) - level(half), 0.02f)
        // 最大值取 LAF，等于终值；最小值是开头的安静段
        assertEquals(loudDb, half.maxDb, 0.02f)
        assertEquals(-60f + 112.35f, half.minDb, 0.02f)
    }

    @Test
    fun shortBurstsAreUnderreadLikeAFastMeter() {
        // 10 ms 的响声：Fast 时间计权只上升到 1 − e^(−0.08) ≈ 7.7 %，最大值比稳态低约 11 dB。
        // A 计权滤波器的输出要约 0.3 ms 才建立起来，10 ms 的短声因此再低约 0.1 dB
        val analyzer = SoundAnalyzer()
        analyzer.feed(sine(1000.0, rmsOf(-70.0), 0.5))
        val burst = analyzer.process(sine(1000.0, rmsOf(-20.0), 0.01, startSample = rate / 2), rate)!!
        assertEquals(-20f + 112.35f + 10 * log10(1 - exp(-0.08)).toFloat(), burst.maxDb, 0.2f)
    }

    @Test
    fun minAndMaxWaitForTheFilterToSettle() {
        val out = SoundAnalyzer().feed(sine(1000.0, rmsOf(-30.0), 0.2))
        // 前 5 帧（100 ms）只有读数和平均，第 6 帧起才有最小 / 最大
        out.take(5).forEach { m ->
            assertTrue(m.minDb.isNaN() && m.maxDb.isNaN())
            assertFalse(m.leqDb.isNaN())
            assertNotNull(m.levelDb)
        }
        out.drop(5).forEach { assertEquals(-30f + 112.35f, it.minDb, 0.02f) }
        // 第一帧的读数就已经到位，不从 0 爬上来
        assertEquals(-30f + 112.35f, level(out.first()), 0.02f)
    }

    // ---- 统计 ----

    @Test
    fun leqIsTheEnergyAverageAndMinMaxComeFromLaf() {
        val analyzer = SoundAnalyzer()
        val a = analyzer.feed(sine(1000.0, rmsOf(-40.0), 1.0)).last()
        val b = analyzer.feed(sine(1000.0, rmsOf(-20.0), 1.0, startSample = rate)).last()
        assertEquals(-40f + 112.35f, level(a), 0.02f)
        assertEquals(-20f + 112.35f, level(b), 0.02f)
        assertEquals(level(a), b.minDb, 0.02f)
        assertEquals(level(b), b.maxDb, 0.02f)
        // 各 1 秒、相差 20 dB：LAeq 比大的低 2.97 dB，不是两者的算术平均
        assertEquals(level(b) - 2.97f, b.leqDb, 0.05f)
    }

    @Test
    fun publishesOneMeasurementPerFrame() {
        val out = SoundAnalyzer().feed(sine(1000.0, rmsOf(-23.0), 1.0))
        assertEquals(50, out.size)
        assertTrue(out.all { it.levelDb != null && !it.noSignal && !it.clipping })
        // 频谱要攒够 4096 个采样：前 4 帧（3840 个）为空，第 5 帧起每帧都有
        assertTrue(out.take(4).all { it.spectrum === SpectrumBars.EMPTY })
        out.drop(4).forEach { m ->
            assertEquals(1000f, assertNotNullAndGet(m.spectrum.peakHz), 3f)
            val edges = SoundMath.logBandEdges()
            assertTrue(1000f >= edges[m.spectrum.peakIndex] && 1000f < edges[m.spectrum.peakIndex + 1])
        }
    }

    @Test
    fun spectrumStaysUnweighted() {
        // 50 Hz 和 1 kHz 同样响：A 计权的读数差 30 dB（柱高差 0.375），频谱的峰值柱却差不多高
        // （低频一个频段只含一两个 bin，正弦的主瓣分到相邻频段，所以留几 dB 的余量）
        val low = SoundAnalyzer().feed(sine(50.0, rmsOf(-30.0), 1.0))
        val high = SoundAnalyzer().feed(sine(1000.0, rmsOf(-30.0), 1.0))
        assertEquals(30.2f, high.last().leqDb - low.last().leqDb, 0.1f)
        val lowBars = low.last().spectrum
        val highBars = high.last().spectrum
        assertEquals(50f, assertNotNullAndGet(lowBars.peakHz), 3f)
        assertEquals(highBars.heights[highBars.peakIndex], lowBars.heights[lowBars.peakIndex], 0.06f)
    }

    @Test
    fun turningTheSpectrumOffChangesNothingElse() {
        // 同样的声音喂两份，其中一份中间 20 帧不算频谱（画面看不见时就是这样）
        val signal = sine(1000.0, rmsOf(-30.0), 1.0)
        val whole = SoundAnalyzer()
        val partly = SoundAnalyzer()
        var held = SpectrumBars.EMPTY
        for (i in 0 until 50) {
            val samples = signal.copyOfRange(i * frame, (i + 1) * frame)
            partly.spectrumWanted = i !in 20..39
            val a = whole.process(samples, rate)!!
            val b = partly.process(samples, rate)!!
            // 读数、统计、削波一样
            assertEquals("第 $i 帧", a.copy(spectrum = b.spectrum), b)
            if (partly.spectrumWanted) {
                // 再打开时采样没有断：马上就是同一份频谱，不用重新攒
                assertArrayEquals("第 $i 帧", a.spectrum.heights, b.spectrum.heights, 0f)
                assertEquals(a.spectrum.peakHz, b.spectrum.peakHz)
                held = b.spectrum
            } else {
                assertSame("第 $i 帧", held, b.spectrum)
            }
        }
    }

    // ---- 数字静音 ----

    @Test
    fun silenceHasNoReadingAndIsReportedAfterHalfASecond() {
        val out = SoundAnalyzer().feed(FloatArray(rate))
        assertEquals(50, out.size)
        out.forEach { m ->
            // 数字静音不给读数（不是 −7.7 dB 这种假值），统计里也没有它
            assertNull(m.levelDb)
            assertNull(m.spectrum.peakHz)
            assertEquals(-1, m.spectrum.peakIndex)
            assertTrue(m.minDb.isNaN() && m.leqDb.isNaN() && m.maxDb.isNaN())
        }
        // 刚打开麦克风时开头几帧常是全 0：不到半秒不提示，免得一闪而过
        assertEquals(List(24) { false } + List(26) { true }, out.map { it.noSignal })
    }

    @Test
    fun silentFramesAreLeftOutOfStatisticsAndSpectrum() {
        val analyzer = SoundAnalyzer()
        val first = analyzer.feed(sine(1000.0, rmsOf(-23.0), 0.5)).last()
        val silent = analyzer.feed(FloatArray(rate / 2)).last()
        assertNull(silent.levelDb)
        assertTrue(silent.noSignal)
        // 统计停在有信号的时候，没有被静音拉低
        assertEquals(first.minDb, silent.minDb, 1e-4f)
        assertEquals(first.leqDb, silent.leqDb, 1e-4f)
        assertEquals(first.maxDb, silent.maxDb, 1e-4f)
        assertSame(SpectrumBars.EMPTY, silent.spectrum)
        // 信号回来：读数立刻就位（时间计权重新起步，不从静音慢慢爬），频谱只用有效采样
        val back = analyzer.feed(sine(2000.0, rmsOf(-23.0), 0.1))
        assertFalse(back.first().noSignal)
        assertEquals(-23f + 112.35f + AWeightingFilter.analogDb(2000.0).toFloat(), level(back.first()), 0.1f)
        assertEquals(2000f, assertNotNullAndGet(back.last().spectrum.peakHz), 3f)
    }

    @Test
    fun signalAfterSilenceStartsStatistics() {
        val analyzer = SoundAnalyzer()
        analyzer.feed(FloatArray(rate / 4))
        val m = analyzer.feed(sine(1000.0, rmsOf(-60.0), 0.5)).last()
        assertEquals(level(m), m.minDb, 0.02f)
        assertEquals(level(m), m.maxDb, 0.02f)
    }

    // ---- 削波 ----

    @Test
    fun clippingIsHeldForAboutOneSecond() {
        val analyzer = SoundAnalyzer()
        val loud = FloatArray(frame) { if (it % 2 == 0) 1f else -1f }
        assertTrue(analyzer.process(loud, rate)!!.clipping)
        val quiet = sine(500.0, rmsOf(-23.0), 1.2, startSample = 0)
        val after = analyzer.feed(quiet).map { it.clipping }
        // 之后 49 帧（共约 1 秒）仍然提示，再往后消失
        assertEquals(List(49) { true } + List(after.size - 49) { false }, after)
    }

    @Test
    fun clippingLooksAtTheRawSignal() {
        // 满幅附近的 20 Hz：A 计权后很小，但麦克风确实削波了
        val m = SoundAnalyzer().feed(sine(20.0, 0.999 / sqrt(2.0), 0.2)).last()
        assertTrue(m.clipping)
        assertTrue(level(m) < 112.35f - 40f)
    }

    // ---- 时间戳 ----

    @Test
    fun replayedFramesAreSkipped() {
        val analyzer = SoundAnalyzer()
        val tone = sine(1000.0, rmsOf(-30.0), 0.02)
        assertNotNull(analyzer.process(tone, rate, timestampNanos = 1_000_000_000L))
        // 重新订阅时重放的最后一帧：已经算过，不再算一次
        assertNull(analyzer.process(tone, rate, timestampNanos = 1_000_000_000L))
        assertNull(analyzer.process(tone, rate, timestampNanos = 900_000_000L))
        assertNotNull(analyzer.process(tone, rate, timestampNanos = 1_020_000_000L))
    }

    @Test
    fun aGapRestartsTheWeightingButKeepsStatistics() {
        val analyzer = SoundAnalyzer()
        var ts = 0L
        val step = 20_000_000L
        val loud = sine(1000.0, rmsOf(-20.0), 1.0)
        for (i in 0 until 50) {
            ts += step
            analyzer.process(loud.copyOfRange(i * frame, (i + 1) * frame), rate, timestampNanos = ts)
        }
        // 退到后台 5 秒再回来：采样不连续，读数直接是新的声音，而不是从刚才的响声慢慢衰减
        ts += 5_000_000_000L
        val quiet = analyzer.process(sine(1000.0, rmsOf(-50.0), 0.02), rate, timestampNanos = ts)!!
        assertEquals(-50f + 112.35f, level(quiet), 0.1f)
        assertEquals(-20f + 112.35f, quiet.maxDb, 0.02f)
        // 频谱缓冲也清了，攒够 4096 个采样前为空
        assertSame(SpectrumBars.EMPTY, quiet.spectrum)
        // 没有断档时则照常衰减
        val continuous = SoundAnalyzer()
        continuous.feed(loud)
        val decaying = continuous.process(sine(1000.0, rmsOf(-50.0), 0.02, startSample = rate), rate)!!
        assertTrue(level(decaying) > -20f + 112.35f - 1f)
    }

    // ---- 校准 ----

    @Test
    fun userCalibrationShiftsReadingAndStatisticsTogether() {
        val analyzer = SoundAnalyzer()
        val tone = sine(1000.0, rmsOf(-30.0), 1.0)
        val before = analyzer.feed(tone).last()
        analyzer.userCalibrationDb = -3.5f
        val after = analyzer.process(sine(1000.0, rmsOf(-30.0), 0.02, startSample = rate), rate)!!
        assertEquals(level(before) - 3.5f, level(after), 0.02f)
        assertEquals(before.minDb - 3.5f, after.minDb, 0.02f)
        assertEquals(before.leqDb - 3.5f, after.leqDb, 0.02f)
        assertEquals(before.maxDb - 3.5f, after.maxDb, 0.02f)
    }

    // ---- 边界 ----

    @Test
    fun emptyFramesAndTooLowRatesAreIgnored() {
        val analyzer = SoundAnalyzer()
        assertNull(analyzer.process(FloatArray(0), rate))
        assertNull(analyzer.process(FloatArray(100) { 0.1f }, 4_000))
        assertNotNull(analyzer.process(sine(1000.0, 0.1, 0.02), rate))
    }

    @Test
    fun oddFrameSizesGiveTheSameReading() {
        val signal = sine(250.0, rmsOf(-35.0), 1.5)
        val a = SoundAnalyzer().feed(signal, frameSize = 960).last()
        val b = SoundAnalyzer().feed(signal, frameSize = 4801).last()
        assertEquals(level(a), level(b), 0.05f)
        assertEquals(a.leqDb, b.leqDb, 0.05f)
    }

    private fun <T> assertNotNullAndGet(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
