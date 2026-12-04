package dev.toolbox.feature.spectrum

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class SpectrumRecordingTest {

    private val columns = SpectrumRecording.COLUMNS

    private fun index(key: String) = columns.indexOfFirst { it.key == key }.also { assertTrue("no column $key", it >= 0) }

    @Test
    fun `columns have valid unique keys`() {
        val keys = columns.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { Regex("[a-z0-9_]+").matches(it) })
        assertEquals(3 + 10 + 2, columns.size)
        assertEquals(SpectrumRecording.CLIPPED, columns.lastIndex)
        assertEquals("offset_db", columns[SpectrumRecording.OFFSET_DB].key)
        assertEquals("oct_31_5", columns[SpectrumRecording.FIRST_OCTAVE].key)
        assertEquals("oct_16k", columns[SpectrumRecording.OFFSET_DB - 1].key)
        assertEquals(columns.size, SpectrumRecordRows().row.size)
    }

    @Test
    fun `octave edges are a factor of two apart and centred on 1 kHz`() {
        val e = SpectrumRecording.OCTAVE_EDGES_HZ
        assertEquals(11, e.size)
        for (i in 0 until e.size - 1) assertEquals(2f, e[i + 1] / e[i], 1e-4f)
        // 1 kHz 那一带（第 6 个）的几何中心正好是 1 kHz
        assertEquals(1000f, sqrt(e[5] * e[6]), 0.01f)
    }

    @Test
    fun `rows come out twenty times a second`() {
        val rows = SpectrumRecordRows()
        var count = 0
        // 50 帧 × 960 个采样 = 1 秒 @ 48 kHz
        repeat(50) { if (rows.add(null, 960, 48_000, 48_000f / 4096, 0f, false)) count++ }
        assertEquals(20, count)
    }

    @Test
    fun `a row without any spectrum leaves the levels empty but keeps offset and clipping`() {
        val rows = SpectrumRecordRows()
        assertFalse(rows.add(null, 960, 48_000, 48_000f / 4096, 117.5f, true))
        assertFalse(rows.add(null, 960, 48_000, 48_000f / 4096, 117.5f, false))
        assertTrue(rows.add(null, 960, 48_000, 48_000f / 4096, 117.5f, false))
        val row = rows.row
        for (i in 0 until SpectrumRecording.OFFSET_DB) assertTrue("column $i", row[i].isNaN())
        assertEquals(117.5, row[SpectrumRecording.OFFSET_DB], 1e-6)
        assertEquals(1.0, row[SpectrumRecording.CLIPPED], 0.0)
        // 削波只算这一行：下一行（上一行多出的 480 个采样 + 两帧）没有就是 0
        assertFalse(rows.add(null, 960, 48_000, 48_000f / 4096, 117.5f, false))
        assertTrue(rows.add(null, 960, 48_000, 48_000f / 4096, 117.5f, false))
        assertEquals(0.0, rows.row[SpectrumRecording.CLIPPED], 0.0)
    }

    @Test
    fun `a 1 kHz tone shows up as the peak, the total and the 1 kHz octave`() {
        val rate = 48_000
        val amplitude = 0.5
        val analyzer = SpectrumAnalyzer()
        val rows = SpectrumRecordRows()
        var t = 0L
        var got = false
        val offset = 100f
        // 先攒满 FFT 窗口，再出几行
        repeat(30) { f ->
            val frame = FloatArray(960) { i -> (amplitude * sin(2 * PI * 1000.0 * (f * 960 + i) / rate)).toFloat() }
            t += 20_000_000L
            analyzer.process(frame, rate, offset, FrequencyAxis.LOG, Averaging.LIVE, t) ?: return@repeat
            if (rows.add(analyzer.lastFramePower, frame.size, rate, analyzer.currentBinHz, offset, analyzer.lastFrameClipped)) {
                if (!rows.row[SpectrumRecording.PEAK_HZ].isNaN()) got = true
            }
        }
        assertTrue(got)
        val row = rows.row
        // 正弦的均方 A²/2 → dBFS，加上偏移
        val expected = 10 * log10(amplitude * amplitude / 2) + offset
        assertEquals(1000.0, row[index("peak_hz")], 2.0)
        assertEquals(expected, row[index("peak_db")], 0.5)
        assertEquals(expected, row[index("total_db")], 0.2)
        assertEquals(expected, row[index("oct_1k")], 0.5)
        // 别的频带低得多
        assertTrue(row[index("oct_250")] < expected - 40)
        assertTrue(row[index("oct_4k")] < expected - 40)
        assertEquals(offset.toDouble(), row[SpectrumRecording.OFFSET_DB], 1e-6)
        assertEquals(0.0, row[SpectrumRecording.CLIPPED], 0.0)
    }

    @Test
    fun `octaves entirely above the Nyquist frequency are empty`() {
        val rows = SpectrumRecordRows()
        val power = DoubleArray(2048) { 1e-6 }
        val rate = 16_000
        // 16 kHz 采样：上限 8 kHz，16 kHz 那一带（11.3–22.6 kHz）没有数据，8 kHz 那一带有一部分
        var ready = false
        repeat(3) { ready = rows.add(power, 320, rate, rate / 4096f, 0f, false) }
        assertTrue(ready)
        assertTrue(rows.row[index("oct_16k")].isNaN())
        assertFalse(rows.row[index("oct_8k")].isNaN())
        assertFalse(rows.row[index("total_db")].isNaN())
    }

    @Test
    fun `reset drops a half-built row`() {
        val rows = SpectrumRecordRows()
        rows.add(null, 960, 48_000, 48_000f / 4096, 0f, false)
        rows.add(null, 960, 48_000, 48_000f / 4096, 0f, false)
        rows.reset()
        assertFalse(rows.add(null, 960, 48_000, 48_000f / 4096, 0f, false))
        assertFalse(rows.add(null, 960, 48_000, 48_000f / 4096, 0f, false))
        assertTrue(rows.add(null, 960, 48_000, 48_000f / 4096, 0f, false))
    }
}
