package dev.toolbox.feature.spectrum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** [SpectrumAnalyzer]：一帧一帧喂进去，峰值、电平、平均方式、频谱图、静音和削波。 */
class SpectrumAnalyzerTest {

    private val rate = 48_000
    private val frame = 960
    private val frameNanos = 20_000_000L

    /** 1 kHz 在对数轴上落在第 22 段。 */
    private val toneBand = 22

    private fun tone(hz: Double, seconds: Double, amplitude: Double = 0.1, r: Int = rate) =
        FloatArray((seconds * r).toInt()) { (amplitude * sin(2 * PI * hz * it / r)).toFloat() }

    /** 很小的白噪声（约 −90 dBFS），不算数字静音。 */
    private fun hiss(seconds: Double, seed: Int = 5): FloatArray {
        val random = Random(seed)
        return FloatArray((seconds * rate).toInt()) { (random.nextFloat() - 0.5f) * 1e-4f }
    }

    private inner class Feeder(
        val analyzer: SpectrumAnalyzer = SpectrumAnalyzer(),
        var offset: Float = 0f,
        var axis: FrequencyAxis = FrequencyAxis.LOG,
        var averaging: Averaging = Averaging.LIVE,
        val sampleRate: Int = rate,
    ) {
        private var ts = 1_000_000_000L
        private val frameSize = sampleRate / 50

        fun feed(signal: FloatArray): List<SpectrumFrame> {
            val out = ArrayList<SpectrumFrame>()
            var i = 0
            while (i < signal.size) {
                val end = min(signal.size, i + frameSize)
                analyzer.process(signal.copyOfRange(i, end), sampleRate, offset, axis, averaging, ts)?.let { out += it }
                ts += frameNanos
                i = end
            }
            return out
        }
    }

    private val toneDb = 20 * log10(0.1 / sqrt(2.0))

    @Test
    fun `a steady tone gives its frequency and level`() {
        val out = Feeder().feed(tone(1000.0, 1.0))
        // 4096 个采样（约 85 ms）攒满之前没有频谱
        assertTrue(out.take(4).all { it.bandDb == null })
        assertNotNull(out[4].bandDb)
        val last = out.last()
        assertEquals(SpectrumMath.binHz(rate), last.binHz, 0f)
        assertEquals(24_000f, last.nyquistHz, 0f)
        val peak = last.peak!!
        assertEquals(1000f, peak.frequencyHz, 1f)
        assertEquals(toneDb, peak.levelDb.toDouble(), 0.2)
        assertEquals(toneBand, last.peakBand)
        val bands = last.bandDb!!
        // 频段功率里包含这个音
        assertTrue(bands[toneBand] > peak.levelDb - 0.5f)
        // 别的频段只有泄漏，低得多
        assertTrue(bands[5] < peak.levelDb - 60f)
        assertFalse(last.noSignal)
        assertFalse(last.clipping)
        assertNull(last.holdDb)
    }

    @Test
    fun `the source offset turns dBFS into sound pressure level`() {
        val out = Feeder(offset = 112.35f).feed(tone(1000.0, 0.5))
        assertEquals(toneDb + 112.35, out.last().peak!!.levelDb.toDouble(), 0.2)
    }

    @Test
    fun `linear axis puts the tone in its band`() {
        val out = Feeder(axis = FrequencyAxis.LINEAR).feed(tone(1000.0, 0.5))
        assertEquals(FrequencyAxis.LINEAR, out.last().axis)
        assertEquals(1, out.last().peakBand)
    }

    @Test
    fun `digital silence reports no signal`() {
        val f = Feeder()
        f.feed(tone(1000.0, 0.5))
        val silent = f.feed(FloatArray(rate))
        assertFalse(silent[5].noSignal)
        val last = silent.last()
        assertTrue(last.noSignal)
        assertNull(last.bandDb)
        assertNull(last.peak)
        assertEquals(-1, last.peakBand)
    }

    @Test
    fun `average follows more slowly than live`() {
        val live = Feeder(averaging = Averaging.LIVE)
        val avg = Feeder(averaging = Averaging.AVERAGE)
        val signal = tone(1000.0, 2.0)
        val liveBefore = live.feed(signal).last().bandDb!![toneBand]
        val avgBefore = avg.feed(signal).last().bandDb!![toneBand]
        assertEquals(liveBefore, avgBefore, 0.3f)
        // 音停了 0.5 秒（窗口里的余音约 85 ms）
        val quiet = hiss(0.5)
        val liveAfter = live.feed(quiet).last().bandDb!![toneBand]
        val avgAfter = avg.feed(quiet).last().bandDb!![toneBand]
        assertTrue("实时降了 ${liveBefore - liveAfter} dB", liveBefore - liveAfter > 12f)
        assertTrue("平均降了 ${avgBefore - avgAfter} dB", avgBefore - avgAfter < 3f)
    }

    @Test
    fun `peak hold keeps the maximum`() {
        val f = Feeder(averaging = Averaging.PEAK_HOLD)
        val loud = f.feed(tone(1000.0, 1.0)).last()
        val held = f.feed(hiss(1.0)).last()
        val hold = held.holdDb!!
        assertEquals(loud.bandDb!![toneBand], hold[toneBand], 0.5f)
        // 实时的已经降下去了
        assertTrue(held.bandDb!![toneBand] < hold[toneBand] - 30f)
        // 峰值读数按保持的频谱
        assertEquals(1000f, held.peak!!.frequencyHz, 1f)
        assertEquals(toneDb, held.peak.levelDb.toDouble(), 0.5)
    }

    @Test
    fun `switching to peak hold starts afresh`() {
        val f = Feeder(averaging = Averaging.PEAK_HOLD)
        f.feed(tone(1000.0, 1.0))
        f.averaging = Averaging.LIVE
        f.feed(hiss(1.0))
        f.averaging = Averaging.PEAK_HOLD
        val restarted = f.feed(hiss(0.2)).last()
        // 之前那个音不在保持里了
        assertTrue(restarted.holdDb!![toneBand] < toneDb - 30f)
    }

    @Test
    fun `spectrogram rows are newest first and keep eight seconds`() {
        val f = Feeder()
        f.feed(tone(1000.0, 1.0))
        val rows = f.feed(hiss(0.4)).last().spectrogram!!.rows
        // 1.4 秒，每行 0.2 秒
        assertEquals(7, rows.size)
        // 最新一行是安静的，往下是有音的
        assertTrue(rows[0][toneBand] < rows[2][toneBand] - 40f)
        assertEquals(toneDb, rows[6][toneBand].toDouble(), 1.0)
        // 数字静音的行没有数据
        val silentRows = f.feed(FloatArray((0.4 * rate).toInt())).last().spectrogram!!.rows
        assertTrue(silentRows[0].all { it.isNaN() })
        // 最多 40 行
        val full = f.feed(hiss(10.0)).last().spectrogram!!.rows
        assertEquals(SpectrumMath.SPECTROGRAM_ROWS, full.size)
    }

    @Test
    fun `spectrogram is kept for both axes`() {
        val f = Feeder()
        f.feed(tone(1000.0, 1.0))
        f.axis = FrequencyAxis.LINEAR
        val linear = f.feed(tone(1000.0, 0.02)).last()
        val spectrogram = linear.spectrogram!!
        assertEquals(FrequencyAxis.LINEAR, spectrogram.axis)
        val rows = spectrogram.rows
        assertEquals(5, rows.size)
        // 线性轴上 1 kHz 在第 1 段
        assertTrue(rows[0][1] > rows[0][10] + 40f)
        // 一行没变时给同一个对象，界面不用重画
        val again = f.feed(tone(1000.0, 0.02)).last()
        assertTrue(again.spectrogram === linear.spectrogram)
    }

    @Test
    fun `clipping is flagged for about a second`() {
        val f = Feeder()
        val square = FloatArray((0.2 * rate).toInt()) { if (sin(2 * PI * 500.0 * it / rate) >= 0) 1f else -1f }
        assertTrue(f.feed(square).last().clipping)
        val after = f.feed(tone(1000.0, 1.5))
        assertTrue(after[20].clipping)
        assertFalse(after.last().clipping)
    }

    @Test
    fun `44_1 kHz input`() {
        val r = 44_100
        val f = Feeder(sampleRate = r)
        val last = f.feed(tone(1000.0, 1.0, r = r)).last()
        assertEquals(22_050f, last.nyquistHz, 0f)
        assertEquals(r / 4096f, last.binHz, 1e-4f)
        assertEquals(1000f, last.peak!!.frequencyHz, 1f)
    }

    @Test
    fun `stale timestamps are skipped`() {
        val a = SpectrumAnalyzer()
        val chunk = tone(1000.0, 0.02)
        assertNotNull(a.process(chunk, rate, 0f, FrequencyAxis.LOG, Averaging.LIVE, 1_000_000_000L))
        assertNull(a.process(chunk, rate, 0f, FrequencyAxis.LOG, Averaging.LIVE, 1_000_000_000L))
        assertNull(a.process(chunk, rate, 0f, FrequencyAxis.LOG, Averaging.LIVE, 900_000_000L))
        assertNotNull(a.process(chunk, rate, 0f, FrequencyAxis.LOG, Averaging.LIVE, 1_020_000_000L))
    }

    @Test
    fun `peak readings follow a new tone within a fraction of a second`() {
        val f = Feeder()
        f.feed(tone(1000.0, 1.0))
        val out = f.feed(tone(2000.0, 0.5, amplitude = 0.3))
        assertEquals(2000f, out.last().peak!!.frequencyHz, 1f)
        // 峰值每 0.2 秒更新一次，不是每帧都变
        val changes = out.mapNotNull { it.peak }.zipWithNext().count { (a, b) -> a != b }
        assertTrue("峰值变了 $changes 次", changes <= 3)
    }
}
