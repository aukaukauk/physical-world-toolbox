package dev.toolbox.feature.sound

import androidx.compose.runtime.Immutable
import dev.toolbox.core.source.audio.MicAudioSource

/** 一次频谱：28 根柱子的高度比例（0..1）和峰值。 */
@Immutable
class SpectrumBars(
    /** 每根柱子的高度比例 0..1，长度 [SoundMath.SPECTRUM_BANDS]。不要修改。 */
    val heights: FloatArray,
    /** 最高那根柱子的下标；没有信号时为 −1。 */
    val peakIndex: Int,
    /** 峰值频段里最强成分的频率（Hz）；没有信号时为 null。 */
    val peakHz: Float?,
)

/**
 * 一个约 125 ms 的分析结果。电平都是未校准的近似声压级（dB）。
 *
 * [levelDb] 为 null 表示这一段没有有效信号（数字静音，见 [SoundMath.NO_SIGNAL_DBFS]）：
 * 这样的段不计入最小 / 平均 / 最大，也不进频谱，此时频谱为空。还没有过有效段时统计是 NaN。
 */
data class SoundMeasurement(
    val levelDb: Float?,
    val minDb: Float,
    val leqDb: Float,
    val maxDb: Float,
    /** 最近约 1 秒内出现过接近满幅的采样。 */
    val clipping: Boolean,
    val spectrum: SpectrumBars,
) {
    /** 这一段没有收到声音信号。 */
    val noSignal: Boolean get() = levelDb == null
}

/**
 * 把连续的采样切成约 125 ms 一段，每段算一次电平、更新统计，并对最近 4096 个采样做一次频谱。
 * 有状态、不是线程安全的：同一时间只能在一个线程里调用 [process]（ViewModel 里在 Default 线程上串行调用）。
 *
 * 统计（最小 / 平均 / 最大）从创建开始一直累计，对应「这次打开页面」。
 */
class SoundAnalyzer {
    private var stats = LevelStatistics()
    private val spectrum = PowerSpectrum(SoundMath.FFT_SIZE)
    private val power = DoubleArray(SoundMath.FFT_SIZE / 2)
    private val edges = SoundMath.logBandEdges()

    /** 最近 FFT_SIZE 个 **有效** 采样的环形缓冲（没有信号的段不放进来）。 */
    private val ring = FloatArray(SoundMath.FFT_SIZE)
    private var ringPos = 0
    private var ringFilled = 0
    private val fftInput = FloatArray(SoundMath.FFT_SIZE)

    private var sampleRate = 0
    private var audioSource = MicAudioSource.VOICE_RECOGNITION
    /** dBFS → 近似声压级的偏移，按实际音源取（见 [SoundMath.splOffset]）。 */
    private var splOffset = SoundMath.splOffset(audioSource)
    private var windowSize = 0
    /** 当前这一段的采样，段结束、确认有信号后才放进 [ring]。 */
    private var windowSamples = FloatArray(0)
    private var windowFill = 0
    private var windowEnergy = 0.0
    private var windowClipped = false
    private var windowsSinceClip = Int.MAX_VALUE

    /**
     * 加入一帧采样。凑满一段时返回这一段的结果，否则返回 null。
     * 一帧里凑满多段时只返回最后一段（统计仍然逐段累计）。
     */
    fun process(samples: FloatArray, sampleRateHz: Int, source: MicAudioSource = MicAudioSource.VOICE_RECOGNITION): SoundMeasurement? {
        if (source != audioSource) {
            // 换了音源（例如重试后退到了另一个音源）：灵敏度不同，之前的统计不能和之后的混在一起
            audioSource = source
            splOffset = SoundMath.splOffset(source)
            stats = LevelStatistics()
            reset(sampleRateHz)
        }
        if (sampleRateHz != sampleRate) reset(sampleRateHz)
        var result: SoundMeasurement? = null
        for (s in samples) {
            windowSamples[windowFill] = s
            windowEnergy += s.toDouble() * s
            if (s >= SoundMath.CLIP_THRESHOLD || s <= -SoundMath.CLIP_THRESHOLD) windowClipped = true
            windowFill++
            if (windowFill == windowSize) result = finishWindow()
        }
        return result
    }

    private fun finishWindow(): SoundMeasurement {
        val meanSquare = windowEnergy / windowSize
        val signal = SoundMath.hasSignal(meanSquare)
        val level = if (signal) SoundMath.dbfsToApproxSpl(SoundMath.meanSquareToDbfs(meanSquare), splOffset) else null
        if (level != null) {
            stats.add(level)
            pushToRing(windowSamples, windowSize)
        }
        windowsSinceClip = when {
            windowClipped -> 0
            windowsSinceClip < CLIP_HOLD_WINDOWS -> windowsSinceClip + 1
            else -> windowsSinceClip
        }
        windowFill = 0
        windowEnergy = 0.0
        windowClipped = false
        return SoundMeasurement(
            levelDb = level,
            minDb = stats.minDb,
            leqDb = stats.leqDb,
            maxDb = stats.maxDb,
            clipping = windowsSinceClip < CLIP_HOLD_WINDOWS,
            spectrum = if (signal) computeSpectrum() else emptySpectrum(),
        )
    }

    private fun pushToRing(samples: FloatArray, count: Int) {
        for (i in 0 until count) {
            ring[ringPos] = samples[i]
            ringPos = (ringPos + 1) % ring.size
            if (ringFilled < ring.size) ringFilled++
        }
    }

    private fun emptySpectrum() = SpectrumBars(FloatArray(SoundMath.SPECTRUM_BANDS), -1, null)

    private fun computeSpectrum(): SpectrumBars {
        val n = ring.size
        if (ringFilled < n) return emptySpectrum()
        // 环形缓冲按时间顺序展开
        for (i in 0 until n) fftInput[i] = ring[(ringPos + i) % n]
        spectrum.compute(fftInput, power)
        val binHz = sampleRate.toFloat() / n
        val bands = SoundMath.aggregateBands(power, binHz, edges)
        val heights = FloatArray(bands.size) { SoundMath.bandHeight(bands[it]) }
        val peak = SoundMath.argMax(bands)
        val silent = peak < 0 || heights[peak] <= 0f
        return SpectrumBars(
            heights = heights,
            peakIndex = if (silent) -1 else peak,
            peakHz = if (silent) null else SoundMath.peakFrequencyInBand(power, binHz, edges[peak], edges[peak + 1]),
        )
    }

    private fun reset(sampleRateHz: Int) {
        sampleRate = sampleRateHz
        windowSize = (sampleRateHz / WINDOWS_PER_SECOND).coerceAtLeast(1)
        windowSamples = FloatArray(windowSize)
        windowFill = 0
        windowEnergy = 0.0
        windowClipped = false
        ringFilled = 0
        ringPos = 0
    }

    companion object {
        /** 每秒 8 段，一段 125 ms。 */
        const val WINDOWS_PER_SECOND = 8

        /** 削波提示至少保留约 1 秒，否则一闪而过看不清。 */
        const val CLIP_HOLD_WINDOWS = 8
    }
}
