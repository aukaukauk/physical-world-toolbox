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

/** [SpectrumAnalyzer]：一帧一帧喂进去，峰值、电平、最大值、频谱图、静音和削波。 */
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
        val sampleRate: Int = rate,
    ) {
        private var ts = 1_000_000_000L
        private val frameSize = sampleRate / 50

        fun feed(signal: FloatArray): List<SpectrumFrame> {
            val out = ArrayList<SpectrumFrame>()
            var i = 0
            while (i < signal.size) {
                val end = min(signal.size, i + frameSize)
                analyzer.process(signal.copyOfRange(i, end), sampleRate, offset, ts)?.let { out += it }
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
        // 一直一样响，最大值就是现在的
        assertEquals(bands[toneBand], last.markDb!![toneBand], 0.1f)
    }

    @Test
    fun `the source offset turns dBFS into sound pressure level`() {
        val out = Feeder(offset = 112.35f).feed(tone(1000.0, 0.5))
        assertEquals(toneDb + 112.35, out.last().peak!!.levelDb.toDouble(), 0.2)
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
        assertNull(last.markDb)
        assertNull(last.peak)
        assertEquals(-1, last.peakBand)
    }

    @Test
    fun `marks stay for a while and then fall`() {
        val marks = PeakMarks(1)
        fun step(db: Float, seconds: Double) = marks.update(floatArrayOf(db), seconds)[0]
        assertEquals(60f, step(60f, 0.02), 0f)
        // 更高的马上跟上去
        assertEquals(70f, step(70f, 0.02), 0f)
        assertEquals(70f, step(30f, 1.4), 0f)
        // 停够了再落，每秒 25 dB
        assertEquals(65f, step(30f, 0.2), 1e-3f)
        assertEquals(60f, step(30f, 0.2), 1e-3f)
        // 落到现在的电平为止
        assertEquals(58f, step(58f, 0.2), 0f)
        assertEquals(57.5f, step(57.5f, 0.2), 0f)
        marks.clear()
        assertEquals(20f, step(20f, 0.02), 0f)
    }

    @Test
    fun `marks keep a tone that has just stopped`() {
        val f = Feeder()
        val loud = f.feed(tone(1000.0, 1.0)).last()
        val after = f.feed(hiss(1.0)).last()
        assertEquals(loud.bandDb!![toneBand], after.markDb!![toneBand], 0.5f)
        // 柱子已经降下去了，峰值读数跟着现在的声音
        assertTrue(after.bandDb!![toneBand] < after.markDb[toneBand] - 30f)
        assertTrue(after.peak!!.levelDb < toneDb - 30)
        // 横线一直不比柱子低
        for (frame in f.feed(hiss(5.0))) {
            for (b in 0 until SpectrumMath.BANDS) assertTrue(frame.markDb!![b] >= frame.bandDb!![b])
        }
    }

    @Test
    fun `silence forgets the marks`() {
        val f = Feeder()
        f.feed(tone(1000.0, 1.0))
        f.feed(FloatArray(rate))
        val again = f.feed(hiss(0.3)).last()
        assertTrue(again.markDb!![toneBand] < toneDb - 30f)
    }

    /** 1 kHz 落在频谱图的第几列。 */
    private val toneColumn = SpectrumMath.bandOf(1000f, SpectrumMath.bandEdges(24_000f, SpectrumMath.SPECTROGRAM_COLUMNS))

    @Test
    fun `spectrogram rows are newest first and keep eight seconds`() {
        val f = Feeder()
        f.feed(tone(1000.0, 1.0))
        val rows = f.feed(hiss(0.4)).last().spectrogram!!.rows
        // 1.4 秒，每行 0.04 秒
        assertEquals(35, rows.size)
        assertEquals(SpectrumMath.SPECTROGRAM_COLUMNS, rows[0].size)
        // 上面是安静的，往下是有音的，最早的还没攒够一个窗口
        assertTrue(rows[0][toneColumn] < rows[15][toneColumn] - 40f)
        assertTrue(rows[15].indices.maxBy { rows[15][it] } in toneColumn - 1..toneColumn + 1)
        assertTrue(rows.last().all { it.isNaN() })
        // 数字静音的行没有数据
        val silentRows = f.feed(FloatArray((0.4 * rate).toInt())).last().spectrogram!!.rows
        assertTrue(silentRows[0].all { it.isNaN() })
        // 最多 8 秒
        val full = f.feed(hiss(10.0)).last().spectrogram!!.rows
        assertEquals(SpectrumMath.SPECTROGRAM_ROWS, full.size)
        assertEquals(8.0, SpectrumMath.SPECTROGRAM_ROWS * SpectrumMath.ROW_SECONDS, 1e-9)
    }

    @Test
    fun `spectrogram separates neighbouring harmonics`() {
        val low = tone(1000.0, 1.0)
        val high = tone(1200.0, 1.0)
        val row = Feeder().feed(FloatArray(low.size) { low[it] + high[it] }).last().spectrogram!!.rows[0]
        val highColumn = SpectrumMath.bandOf(1200f, SpectrumMath.bandEdges(24_000f, SpectrumMath.SPECTROGRAM_COLUMNS))
        val between = row[(toneColumn + highColumn) / 2]
        assertTrue(between < row[toneColumn] - 20f)
        assertTrue(between < row[highColumn] - 20f)
    }

    @Test
    fun `the same spectrogram is handed out until a new row is in`() {
        val f = Feeder()
        val out = f.feed(tone(1000.0, 1.0))
        val changes = out.map { it.spectrogram }.zipWithNext().count { (a, b) -> a !== b }
        assertEquals(25, changes)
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
        assertNotNull(a.process(chunk, rate, 0f, 1_000_000_000L))
        assertNull(a.process(chunk, rate, 0f, 1_000_000_000L))
        assertNull(a.process(chunk, rate, 0f, 900_000_000L))
        assertNotNull(a.process(chunk, rate, 0f, 1_020_000_000L))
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
