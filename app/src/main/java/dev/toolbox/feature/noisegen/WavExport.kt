package dev.toolbox.feature.noisegen

import dev.toolbox.core.audio.AudioLevel
import java.io.OutputStream
import kotlin.math.roundToInt

/**
 * 「导出 WAV」导出什么：把页面上的当前设置离线渲染成多长、多大的文件。纯数据，单元测试覆盖。
 *
 * - 噪声没有天然的长度，固定导出 [NOISE_SECONDS] 秒；扫频导出完整的一遍（扫频时长那么长，从 20 Hz 到 20 kHz）。
 * - 电平按页面上设的电平（相对满幅的 dBFS）乘进去，和播放时交给 `AudioTrack` 的数字信号一样（系统媒体音量不算在内）；
 *   超出满幅的部分和播放一样削掉。
 * - 开头、结尾和播放一样有 [FADE_IN_SECONDS] / [FADE_OUT_SECONDS] 的升余弦淡入淡出，文件头尾不会「啪」一声。
 */
data class WavExportSpec(val settings: NoiseSettings, val sampleRate: Int) {
    init {
        require(sampleRate > 0)
    }

    val kind: NoiseKind get() = settings.kind

    /** 文件里的秒数。 */
    val seconds: Int get() = if (kind == NoiseKind.SWEEP) settings.sweep.seconds else NOISE_SECONDS

    /** 样本数（单声道，一帧一个样本）。 */
    val frames: Long get() = seconds.toLong() * sampleRate

    val dataBytes: Long get() = frames * Wav.BYTES_PER_SAMPLE

    /** 整个文件的字节数（头 + 样本）。 */
    val fileBytes: Long get() = Wav.HEADER_BYTES + dataBytes

    /** 乘到信号上的线性增益：页面电平。 */
    val gain: Float get() = AudioLevel.dbToGain(settings.levelDb.toDouble())

    companion object {
        /** 噪声导出的时长：一分钟，16 位单声道 48 kHz 约 5.8 MB。 */
        const val NOISE_SECONDS = 60

        /** 和 `AudioOutputConfig` 的淡入淡出一样长。 */
        const val FADE_IN_SECONDS = 0.010
        const val FADE_OUT_SECONDS = 0.025
    }
}

/**
 * 标准 RIFF/WAVE（`WAVE_FORMAT_PCM`）：16 位有符号整数、单声道、小端。纯函数，单元测试覆盖。
 *
 * 量化：`round(x × 32767)`，夹在 −32768..32767（超出满幅的削顶），NaN 当 0。不加抖动：
 * 噪声本身就是随机信号；扫频的电平最低 −36 dB 时均方根约 −48 dBFS，16 位的量化误差（约 −101 dBFS）低于它 50 dB 以上，
 * 抖动带来的好处可以忽略，不加还能让同样的设置导出逐字节相同的文件。
 */
object Wav {
    const val HEADER_BYTES = 44
    const val BITS_PER_SAMPLE = 16
    const val BYTES_PER_SAMPLE = BITS_PER_SAMPLE / 8
    const val CHANNELS = 1

    /** RIFF 块大小字段能表示的最大文件（4 GiB − 1）。 */
    const val MAX_FILE_BYTES = 0xFFFF_FFFFL

    private const val FORMAT_PCM = 1
    private const val FULL_SCALE = 32767f

    /** 44 字节的文件头。[dataBytes] 是样本的字节数（`data` 块大小）；RIFF 块大小 = 文件长度 − 8 = 36 + [dataBytes]。 */
    fun header(sampleRate: Int, dataBytes: Long, channels: Int = CHANNELS, bitsPerSample: Int = BITS_PER_SAMPLE): ByteArray {
        require(sampleRate > 0 && channels > 0 && bitsPerSample % 8 == 0)
        require(dataBytes >= 0 && HEADER_BYTES + dataBytes <= MAX_FILE_BYTES) { "WAV 文件不能超过 4 GiB" }
        val blockAlign = channels * bitsPerSample / 8
        val h = ByteArray(HEADER_BYTES)
        ascii(h, 0, "RIFF")
        putInt32(h, 4, HEADER_BYTES - 8 + dataBytes)
        ascii(h, 8, "WAVE")
        ascii(h, 12, "fmt ")
        putInt32(h, 16, 16)
        putInt16(h, 20, FORMAT_PCM)
        putInt16(h, 22, channels)
        putInt32(h, 24, sampleRate.toLong())
        putInt32(h, 28, sampleRate.toLong() * blockAlign)
        putInt16(h, 32, blockAlign)
        putInt16(h, 34, bitsPerSample)
        ascii(h, 36, "data")
        putInt32(h, 40, dataBytes)
        return h
    }

    /** −1..1 的浮点 → 16 位整数，削顶、NaN 当 0。 */
    fun quantize(x: Float): Short {
        if (x.isNaN()) return 0
        return (x * FULL_SCALE).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }

    /** 把 [samples] 的前 [count] 个量化后按小端写进 [out]（从 [offset] 起，占 `count × 2` 字节）。 */
    fun encode(samples: FloatArray, count: Int, out: ByteArray, offset: Int = 0) {
        var p = offset
        for (i in 0 until count) {
            val s = quantize(samples[i]).toInt()
            out[p++] = (s and 0xFF).toByte()
            out[p++] = ((s shr 8) and 0xFF).toByte()
        }
    }

    private fun ascii(b: ByteArray, at: Int, s: String) {
        for (i in s.indices) b[at + i] = s[i].code.toByte()
    }

    private fun putInt16(b: ByteArray, at: Int, v: Int) {
        b[at] = (v and 0xFF).toByte()
        b[at + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun putInt32(b: ByteArray, at: Int, v: Long) {
        for (i in 0 until 4) b[at + i] = ((v shr (8 * i)) and 0xFF).toByte()
    }
}

/**
 * 按 [WavExportSpec] 离线渲染并写出整个 WAV 文件。用一个**新的** [NoiseGenerator]（帧号从 0 起），和播放用的是同一份合成逻辑，
 * 但不碰正在播放的那个实例（随机数、滤波器、扫频相位都是各自的）。纯 JVM，单元测试直接写进内存。
 *
 * 每块 [CHUNK_FRAMES] 帧：渲染 → 乘电平和淡入淡出 → 量化 → 写出，写完一块调一次 [onProgress]（0..1）和 [checkCancelled]
 * （调用方在里面抛 `CancellationException` 就停下，没写完的文件由调用方删）。
 */
object NoiseWavWriter {
    const val CHUNK_FRAMES = 4_800

    fun write(
        spec: WavExportSpec,
        out: OutputStream,
        checkCancelled: () -> Unit = {},
        onProgress: (Float) -> Unit = {},
    ) {
        out.write(Wav.header(spec.sampleRate, spec.dataBytes))
        val generator = NoiseGenerator(spec.sampleRate).apply {
            kind = spec.kind
            sweep = spec.settings.sweep
        }
        val total = spec.frames
        val gain = spec.gain
        val fadeIn = (spec.sampleRate * WavExportSpec.FADE_IN_SECONDS).toLong().coerceAtLeast(1)
        val fadeOut = (spec.sampleRate * WavExportSpec.FADE_OUT_SECONDS).toLong().coerceAtLeast(1)
        val buffer = FloatArray(CHUNK_FRAMES)
        val bytes = ByteArray(CHUNK_FRAMES * Wav.BYTES_PER_SAMPLE)
        var done = 0L
        while (done < total) {
            checkCancelled()
            val n = minOf(CHUNK_FRAMES.toLong(), total - done).toInt()
            generator.render(buffer, n, done)
            for (i in 0 until n) {
                val frame = done + i
                buffer[i] *= gain * envelope(frame, total, fadeIn, fadeOut)
            }
            Wav.encode(buffer, n, bytes)
            out.write(bytes, 0, n * Wav.BYTES_PER_SAMPLE)
            done += n
            onProgress(done.toFloat() / total)
        }
        out.flush()
    }

    /** 第 [frame] 帧的淡入淡出系数（升余弦，和播放一样）。 */
    internal fun envelope(frame: Long, total: Long, fadeIn: Long, fadeOut: Long): Float {
        val inGain = if (frame < fadeIn) AudioLevel.raisedCosine((frame + 1).toDouble() / fadeIn) else 1f
        val left = total - 1 - frame
        val outGain = if (left < fadeOut) AudioLevel.raisedCosine(left.toDouble() / fadeOut) else 1f
        return minOf(inGain, outGain)
    }
}
