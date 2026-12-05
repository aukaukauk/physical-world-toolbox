package dev.toolbox.feature.tacho

import androidx.compose.runtime.Immutable
import dev.toolbox.feature.sound.PowerSpectrum
import dev.toolbox.feature.sound.SoundMath
import dev.toolbox.feature.spectrum.FrequencyAxis
import dev.toolbox.feature.spectrum.SpectrumMath
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 转速表分析的一次输出（每 [TachoAnalyzer.UPDATE_FRAMES] 帧一次）。
 *
 * @property lines 平均过的频谱里的谱线（[TachoMath.findLines]），按频率从低到高；还没平均够（[ready] 为 false）时为空。
 * @property ready 清空之后已经平均了 [TachoAnalyzer.MIN_UPDATES] 次，[lines] 可信（空表就是真的没有谱线）。
 * @property bandDb 对数频率轴上 [SpectrumMath.BANDS] 个频段的电平（dB，已加音源偏移），柱状图用；还没有频谱时为 null。
 *   每次都是新数组。
 * @property binHz 一个 bin 多宽，即频率分辨率；还不知道采样率时为 0。
 * @property noSignal 数字静音持续了 [TachoAnalyzer.NO_SIGNAL_HOLD_SECONDS] 以上。
 * @property clipping 最近 1 秒里有采样接近满幅。
 * @property fill 清空之后攒了多少（0..1），到 1 时 [ready]。
 */
@Immutable
class TachoFrame(
    val lines: List<SpectralLine>,
    val ready: Boolean,
    val bandDb: FloatArray?,
    val binHz: Double,
    val nyquistHz: Float,
    val noSignal: Boolean,
    val clipping: Boolean,
    val fill: Float,
)

/**
 * 声学转速表的分析：最近 [FFT_SIZE] 个采样放在环形缓冲里（48 kHz 时 0.68 秒，一个 bin 1.46 Hz，比频谱分析仪细 8 倍，
 * 电源嗡声和旁边几赫兹的叶片声分得开），每 [UPDATE_FRAMES] 帧（0.2 秒）去直流、加 Hann 窗做一次 FFT，
 * 逐 bin 做时间常数 [AVERAGE_TAU_SECONDS] 的指数平均，再从平均过的频谱里找谱线。
 *
 * 时间戳不比上一帧新（重放的旧帧）的帧丢掉；和上一帧隔了 [MAX_FRAME_GAP_NANOS] 以上、或者采样率变了，缓冲清空重来。
 * 数字静音的帧也清空缓冲，持续 [NO_SIGNAL_HOLD_SECONDS] 报 [TachoFrame.noSignal]。清空之后前 [MIN_UPDATES] 次只攒不报谱线。
 *
 * 有状态、不是线程安全的：每次订阅新建一个，只在分析线程上用。
 */
class TachoAnalyzer {
    private val spectrum = PowerSpectrum(FFT_SIZE)
    private val ring = FloatArray(FFT_SIZE)
    private val window = FloatArray(FFT_SIZE)
    private val bins = DoubleArray(FFT_SIZE / 2)
    private val average = DoubleArray(FFT_SIZE / 2)
    private val bandScratch = DoubleArray(SpectrumMath.BANDS)
    private var ringPos = 0
    private var ringFilled = 0

    private var sampleRate = 0
    private var binHz = 0.0
    private var nyquist = 0f
    private var edges = FloatArray(0)

    private var hasAverage = false
    private var updates = 0
    private var framesSinceUpdate = 0
    private var samplesSinceClear = 0L
    private var lastLines: List<SpectralLine> = emptyList()

    private var silentSamples = 0L
    private var silentFrames = 0
    private var reportedNoSignal = false
    private var clipSamplesLeft = 0L
    private var lastTimestampNanos = NO_TIMESTAMP

    /**
     * 处理一帧。
     *
     * @param offsetDb dBFS → dB 的偏移（音源的标称灵敏度），只影响柱高。
     * @return 到了更新的时候、刚开始或刚结束数字静音时的结果；其余帧（包括重放的旧帧）为 null，界面保持原样。
     */
    fun process(samples: FloatArray, sampleRateHz: Int, timestampNanos: Long, offsetDb: Float = 0f): TachoFrame? {
        if (samples.isEmpty() || sampleRateHz <= 0) return null
        val last = lastTimestampNanos
        if (last != NO_TIMESTAMP) {
            if (timestampNanos <= last) return null
            if (timestampNanos - last > MAX_FRAME_GAP_NANOS) clear()
        }
        lastTimestampNanos = timestampNanos
        if (sampleRateHz != sampleRate) configure(sampleRateHz)
        val n = samples.size

        var sum = 0.0
        var squares = 0.0
        var clipped = false
        for (s in samples) {
            sum += s
            squares += s.toDouble() * s
            if (abs(s) >= SoundMath.CLIP_THRESHOLD) clipped = true
        }
        clipSamplesLeft = if (clipped) (CLIP_HOLD_SECONDS * sampleRateHz).toLong() else max(0L, clipSamplesLeft - n)
        val mean = sum / n
        if (!SoundMath.hasSignal((squares / n - mean * mean).coerceAtLeast(0.0))) {
            clear()
            silentSamples = min(silentSamples + n, Long.MAX_VALUE / 2)
            silentFrames++
            if (silentSamples < NO_SIGNAL_HOLD_SECONDS * sampleRateHz) return null
            // 刚进入静音时马上报，之后照常每 0.2 秒一次
            if (reportedNoSignal && silentFrames % UPDATE_FRAMES != 0) return null
            reportedNoSignal = true
            return frame(offsetDb, noSignal = true, frameSamples = n)
        }
        silentSamples = 0L
        silentFrames = 0
        val recovered = reportedNoSignal
        reportedNoSignal = false

        push(samples)
        samplesSinceClear += n
        framesSinceUpdate++
        if (framesSinceUpdate >= UPDATE_FRAMES) {
            framesSinceUpdate = 0
            if (ringFilled >= FFT_SIZE) update(UPDATE_FRAMES.toDouble() * n / sampleRateHz)
            return frame(offsetDb, noSignal = false, frameSamples = n)
        }
        // 声音刚回来：先把「没有信号」撤掉，不用等下一次更新
        return if (recovered) frame(offsetDb, noSignal = false, frameSamples = n) else null
    }

    private fun configure(rate: Int) {
        sampleRate = rate
        binHz = rate.toDouble() / FFT_SIZE
        nyquist = rate / 2f
        edges = SpectrumMath.bandEdges(FrequencyAxis.LOG, nyquist)
        clear()
    }

    /** 采样不连续或静音：缓冲和平均都清空，从头攒（不和断开前的接在一起平均）。 */
    private fun clear() {
        ringPos = 0
        ringFilled = 0
        hasAverage = false
        updates = 0
        framesSinceUpdate = 0
        samplesSinceClear = 0L
        lastLines = emptyList()
    }

    private fun push(samples: FloatArray) {
        var from = (samples.size - FFT_SIZE).coerceAtLeast(0)
        var remaining = samples.size - from
        while (remaining > 0) {
            val chunk = min(remaining, FFT_SIZE - ringPos)
            System.arraycopy(samples, from, ring, ringPos, chunk)
            ringPos = (ringPos + chunk) % FFT_SIZE
            ringFilled = min(FFT_SIZE, ringFilled + chunk)
            from += chunk
            remaining -= chunk
        }
    }

    /** 缓冲按时间顺序展开、去直流，做 FFT，并进平均；平均够了就找谱线。 */
    private fun update(intervalSeconds: Double) {
        System.arraycopy(ring, ringPos, window, 0, FFT_SIZE - ringPos)
        System.arraycopy(ring, 0, window, FFT_SIZE - ringPos, ringPos)
        var sum = 0.0
        for (v in window) sum += v
        val mean = (sum / FFT_SIZE).toFloat()
        for (i in window.indices) window[i] -= mean
        spectrum.compute(window, bins)
        if (!hasAverage) {
            bins.copyInto(average)
            hasAverage = true
        } else {
            val a = SpectrumMath.smoothing(intervalSeconds, AVERAGE_TAU_SECONDS)
            for (k in bins.indices) average[k] += a * (bins[k] - average[k])
        }
        updates++
        lastLines = if (updates >= MIN_UPDATES) TachoMath.findLines(average, binHz) else emptyList()
    }

    private fun frame(offsetDb: Float, noSignal: Boolean, frameSamples: Int): TachoFrame {
        val ready = !noSignal && updates >= MIN_UPDATES
        val bandDb = if (hasAverage) {
            SoundMath.aggregateBands(average, binHz.toFloat(), edges, bandScratch)
            FloatArray(SpectrumMath.BANDS) { SpectrumMath.levelDb(bandScratch[it], offsetDb) }
        } else {
            null
        }
        return TachoFrame(
            lines = if (ready) lastLines else emptyList(),
            ready = ready,
            bandDb = bandDb,
            binHz = binHz,
            nyquistHz = nyquist,
            noSignal = noSignal,
            clipping = clipSamplesLeft > 0,
            fill = if (ready) 1f else fill(frameSamples),
        )
    }

    /** 攒到出第一批谱线要多少个采样：先攒满一个窗口（凑到下一次更新），再平均 [MIN_UPDATES] − 1 次。 */
    private fun fill(frameSamples: Int): Float {
        val framesToFill = ceil(FFT_SIZE.toDouble() / frameSamples).toInt()
        val firstUpdate = ceil(framesToFill.toDouble() / UPDATE_FRAMES).toInt() * UPDATE_FRAMES
        val needed = (firstUpdate + (MIN_UPDATES - 1) * UPDATE_FRAMES).toLong() * frameSamples
        return (samplesSinceClear.toFloat() / needed).coerceIn(0f, MAX_FILL_BEFORE_READY)
    }

    companion object {
        /** FFT 点数：48 kHz 时 0.68 秒，一个 bin 1.46 Hz。 */
        const val FFT_SIZE = 32_768

        /** 每这么多帧（20 ms 一帧）做一次 FFT。 */
        const val UPDATE_FRAMES = 10

        /** 逐 bin 指数平均的时间常数。 */
        const val AVERAGE_TAU_SECONDS = 1.0

        /** 清空之后平均这么多次才报谱线：单次的功率谱起伏大，噪声里会冒出假的谱线，平均几次才压得住。 */
        const val MIN_UPDATES = 5

        const val NO_SIGNAL_HOLD_SECONDS = 0.5
        const val CLIP_HOLD_SECONDS = 1.0
        const val MAX_FRAME_GAP_NANOS = 300_000_000L

        /** 还没平均够时进度最多显示到这里，免得显示 100 % 却还没有谱线。 */
        private const val MAX_FILL_BEFORE_READY = 0.99f
        private const val NO_TIMESTAMP = Long.MIN_VALUE
    }
}
