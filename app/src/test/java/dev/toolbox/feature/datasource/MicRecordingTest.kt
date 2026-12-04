package dev.toolbox.feature.datasource

import dev.toolbox.core.source.audio.MicAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class MicRecordingTest {

    private val out = DoubleArray(MicRecording.COLUMNS.size)

    @Test
    fun `columns are valid and unique`() {
        val keys = MicRecording.COLUMNS.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(listOf("level_rms", "level_peak", "silent", "clipped", "audio_source"), keys)
        assertEquals("dBFS", MicRecording.COLUMNS[0].unit)
        assertTrue(MicRecording.COLUMNS[0].label.contains("未校准"))
    }

    @Test
    fun `digital silence has no level instead of minus infinity`() {
        MicRecording.fill(FloatArray(960), MicAudioSource.VOICE_RECOGNITION, out)
        assertTrue(out[0].isNaN())
        assertTrue(out[1].isNaN())
        assertEquals(1.0, out[2], 0.0)
        assertEquals(0.0, out[3], 0.0)
        assertEquals(MicRecording.SOURCE_VOICE_RECOGNITION, out[4], 0.0)
        assertTrue(out.none { it.isInfinite() })
    }

    @Test
    fun `full scale sine is about minus three dBFS rms and zero peak`() {
        val samples = FloatArray(960) { sin(2 * PI * 1000 * it / 48_000).toFloat() }
        MicRecording.fill(samples, MicAudioSource.UNPROCESSED, out)
        assertEquals(-3.01, out[0], 0.02)
        assertEquals(0.0, out[1], 0.01)
        assertEquals(0.0, out[2], 0.0)
        assertEquals(1.0, out[3], 0.0) // 到了满幅
        assertEquals(MicRecording.SOURCE_UNPROCESSED, out[4], 0.0)
    }

    @Test
    fun `very quiet signals are not clamped to a floor`() {
        // 16 位最小的一个台阶，一帧里只有一个：均方根约 −149 dBFS，低于页面上的 −120 下限
        val samples = FloatArray(960).also { it[0] = 1f / 32768f }
        MicRecording.fill(samples, MicAudioSource.UNPROCESSED, out)
        assertTrue(out[0] < AudioLevelMath.FLOOR_DBFS)
        assertEquals(0.0, out[2], 0.0)
    }

    @Test
    fun `dbfs of zero and non finite is nan`() {
        assertTrue(MicRecording.dbfs(0.0).isNaN())
        assertTrue(MicRecording.dbfs(Double.NaN).isNaN())
        assertEquals(-20.0, MicRecording.dbfs(0.1), 1e-9)
    }
}
