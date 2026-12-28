package dev.toolbox.feature.soundgen

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.sqrt

class WavExportTest {

    private val rate = 48_000

    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, at: Int): Long =
        (0 until 4).fold(0L) { acc, i -> acc or ((b[at + i].toLong() and 0xFF) shl (8 * i)) }

    private fun ascii(b: ByteArray, at: Int, n: Int = 4) = String(b, at, n, Charsets.US_ASCII)

    /** 从写好的字节里读回样本（−1..1）。 */
    private fun samples(file: ByteArray): FloatArray {
        val n = (file.size - Wav.HEADER_BYTES) / 2
        return FloatArray(n) { i -> u16(file, Wav.HEADER_BYTES + 2 * i).toShort() / 32767f }
    }

    private fun export(settings: SoundSettings): ByteArray {
        val out = ByteArrayOutputStream()
        SoundWavWriter.write(WavExportSpec(settings, rate), out)
        return out.toByteArray()
    }

    @Test
    fun headerFields() {
        val data = 96_000L
        val h = Wav.header(rate, data)
        assertEquals(44, h.size)
        assertEquals("RIFF", ascii(h, 0))
        assertEquals(36 + data, u32(h, 4))
        assertEquals("WAVE", ascii(h, 8))
        assertEquals("fmt ", ascii(h, 12))
        assertEquals(16L, u32(h, 16))
        assertEquals(1, u16(h, 20)) // PCM
        assertEquals(1, u16(h, 22)) // 单声道
        assertEquals(48_000L, u32(h, 24))
        assertEquals(96_000L, u32(h, 28)) // 字节率 = 采样率 × 2
        assertEquals(2, u16(h, 32)) // 块对齐
        assertEquals(16, u16(h, 34))
        assertEquals("data", ascii(h, 36))
        assertEquals(data, u32(h, 40))
    }

    @Test
    fun headerIsLittleEndianForLargeSizes() {
        val h = Wav.header(44_100, 0x01020304L)
        assertArrayEquals(byteArrayOf(0x04, 0x03, 0x02, 0x01), h.copyOfRange(40, 44))
        // 44100 = 0x0000AC44
        assertArrayEquals(byteArrayOf(0x44, 0xAC.toByte(), 0, 0), h.copyOfRange(24, 28))
    }

    @Test(expected = IllegalArgumentException::class)
    fun headerRejectsFilesOver4GiB() {
        Wav.header(rate, 0xFFFF_FFFFL)
    }

    @Test
    fun quantizeClipsAndRounds() {
        assertEquals(0.toShort(), Wav.quantize(0f))
        assertEquals(32767.toShort(), Wav.quantize(1f))
        assertEquals((-32767).toShort(), Wav.quantize(-1f))
        assertEquals(32767.toShort(), Wav.quantize(1.7f))
        assertEquals((-32768).toShort(), Wav.quantize(-3f))
        assertEquals(32767.toShort(), Wav.quantize(Float.POSITIVE_INFINITY))
        assertEquals((-32768).toShort(), Wav.quantize(Float.NEGATIVE_INFINITY))
        assertEquals(0.toShort(), Wav.quantize(Float.NaN))
        assertEquals(16384.toShort(), Wav.quantize(0.5f)) // 16383.5 四舍五入
        assertEquals(1.toShort(), Wav.quantize(1f / 32767f))
    }

    @Test
    fun encodeWritesLittleEndianPairs() {
        val out = ByteArray(8) { 0x55 }
        Wav.encode(floatArrayOf(1f, -1f, 0f), 2, out, offset = 2)
        // 32767 = 0x7FFF，−32767 = 0x8001
        assertArrayEquals(byteArrayOf(0x55, 0x55, 0xFF.toByte(), 0x7F, 0x01, 0x80.toByte(), 0x55, 0x55), out)
    }

    @Test
    fun noiseExportIsSixtySecondsAndSizesMatchHeader() {
        val spec = WavExportSpec(SoundSettings(mode = SoundMode.NOISE, noise = NoiseKind.PINK), rate)
        assertEquals(60, spec.seconds)
        assertEquals(60L * rate, spec.frames)
        assertEquals(60L * rate * 2, spec.dataBytes)
        val file = export(spec.settings)
        assertEquals(spec.fileBytes, file.size.toLong())
        assertEquals(file.size - 8L, u32(file, 4))
        assertEquals(file.size - 44L, u32(file, 40))
    }

    @Test
    fun sweepExportIsOnePass() {
        val settings = SoundSettings(mode = SoundMode.SWEEP, sweep = SweepSettings(SweepMode.LINEAR, seconds = 3))
        val spec = WavExportSpec(settings, rate)
        assertEquals(3, spec.seconds)
        val file = export(settings)
        assertEquals(44 + 3L * rate * 2, file.size.toLong())
        assertEquals(3L * rate * 2, u32(file, 40))
    }

    @Test
    fun toneExportIsSixtySecondsAtTheSetFrequencyAndLevel() {
        val file = export(SoundSettings(hz = 1_000.0, levelDb = -6))
        assertEquals(44 + 60L * rate * 2, file.size.toLong())
        val x = samples(file)
        assertEquals(1_000.0, zeroCrossingHz(x, rate, 2 * rate), 1.0)
        // 正弦峰值就是音量
        assertEquals(0.5012, (rate until 2 * rate).maxOf { abs(x[it]) }.toDouble(), 0.002)
    }

    /** 过零率估计频率（跳过量化成 0 的样本）。 */
    private fun zeroCrossingHz(x: FloatArray, from: Int, to: Int): Double {
        var crossings = 0
        var last = 0f
        for (i in from until to) {
            val v = x[i]
            if (v == 0f) continue
            if (last != 0f && (v > 0) != (last > 0)) crossings++
            last = v
        }
        return crossings / 2.0 / ((to - from).toDouble() / rate)
    }

    @Test
    fun logSweepStartsNear20HzAndEndsNear20kHz() {
        val seconds = 10
        val x = samples(export(SoundSettings(mode = SoundMode.SWEEP, sweep = SweepSettings(SweepMode.LOG, seconds), levelDb = 0)))
        assertEquals(seconds * rate, x.size)
        // 开头 0.5 s：20 → 28 Hz
        val start = zeroCrossingHz(x, 0, rate / 2)
        assertTrue("start $start", start in 18.0..32.0)
        // 结尾 0.1 s（淡出前）：约 19.3 kHz
        val end = zeroCrossingHz(x, x.size - rate / 10, x.size - rate / 50)
        assertTrue("end $end", end in 17_500.0..20_500.0)
        // 中点：20 × 1000^0.5 ≈ 632 Hz
        val mid = zeroCrossingHz(x, x.size / 2 - rate / 20, x.size / 2 + rate / 20)
        assertTrue("mid $mid", mid in 560.0..710.0)
    }

    @Test
    fun linearSweepMidpointIsHalfway() {
        val x = samples(export(SoundSettings(mode = SoundMode.SWEEP, sweep = SweepSettings(SweepMode.LINEAR, 4), levelDb = 0)))
        val mid = zeroCrossingHz(x, x.size / 2 - rate / 100, x.size / 2 + rate / 100)
        assertTrue("mid $mid", mid in 9_500.0..10_500.0)
    }

    private fun rms(x: FloatArray, from: Int, to: Int): Double {
        var s = 0.0
        for (i in from until to) s += x[i].toDouble() * x[i]
        return sqrt(s / (to - from))
    }

    @Test
    fun levelIsAppliedRelativeToFullScale() {
        // 生成器本身 −12 dBFS 均方根，页面电平 −6 dB：文件里约 −18 dBFS（0.126）
        val x = samples(export(SoundSettings(mode = SoundMode.NOISE, noise = NoiseKind.WHITE, levelDb = -6)))
        val r = rms(x, rate, 10 * rate)
        assertEquals(0.25 * 0.5012, r, 0.004)
    }

    @Test
    fun fadesInAndOut() {
        val x = samples(export(SoundSettings(mode = SoundMode.NOISE, noise = NoiseKind.WHITE, levelDb = 0)))
        assertTrue(abs(x[0]) < 0.001f)
        assertEquals(0f, x.last(), 0f)
        assertEquals(1f, SoundWavWriter.envelope(1_000, 10_000, 480, 1_200), 0f)
        assertTrue(SoundWavWriter.envelope(9_999, 10_000, 480, 1_200) == 0f)
    }

    @Test
    fun sameSettingsGiveSameBytesAndDoNotTouchPlayingGenerator() {
        val playing = NoiseGenerator(rate).apply { kind = NoiseKind.PINK }
        val before = FloatArray(256).also { playing.render(it, 256, 0) }
        val a = export(SoundSettings(mode = SoundMode.NOISE, noise = NoiseKind.PINK))
        val b = export(SoundSettings(mode = SoundMode.NOISE, noise = NoiseKind.PINK))
        assertArrayEquals(a, b)
        // 正在放的实例接着往下放，和没导出过的一样
        val reference = NoiseGenerator(rate).apply { kind = NoiseKind.PINK }
        val r = FloatArray(512).also { reference.render(it, 512, 0) }
        val next = FloatArray(256).also { playing.render(it, 256, 256) }
        assertArrayEquals(r.copyOfRange(0, 256), before, 0f)
        assertArrayEquals(r.copyOfRange(256, 512), next, 0f)
    }

    @Test
    fun cancellationStopsBetweenChunks() {
        val out = ByteArrayOutputStream()
        var chunks = 0
        try {
            SoundWavWriter.write(
                WavExportSpec(SoundSettings(mode = SoundMode.NOISE), rate),
                out,
                checkCancelled = { if (++chunks > 3) throw CancellationException("stop") },
            )
        } catch (_: CancellationException) {
        }
        assertEquals(44 + 3 * SoundWavWriter.CHUNK_FRAMES * 2, out.size())
    }

    @Test
    fun progressReachesOne() {
        var last = 0f
        SoundWavWriter.write(WavExportSpec(SoundSettings(mode = SoundMode.SWEEP, sweep = SweepSettings(seconds = 1)), rate), ByteArrayOutputStream(), onProgress = { last = it })
        assertEquals(1f, last, 0f)
    }

    @Test
    fun levelTag() {
        assertEquals("-12dBFS", SoundExportText.levelTag(-12))
        assertEquals("0dBFS", SoundExportText.levelTag(0))
    }
}
