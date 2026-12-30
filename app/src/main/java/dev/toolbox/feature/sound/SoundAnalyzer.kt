package dev.toolbox.feature.sound

import androidx.compose.runtime.Immutable
import dev.toolbox.core.source.audio.MicAudioSource
import kotlin.math.min

/** 一次频谱：28 根柱子的高度比例（0..1）和峰值。 */
@Immutable
class SpectrumBars(
    /** 每根柱子的高度比例 0..1，长度 [SoundMath.SPECTRUM_BANDS]。不要修改。 */
    val heights: FloatArray,
    /** 最高那根柱子的下标；没有信号时为 −1。 */
    val peakIndex: Int,
    /** 峰值频段里最强成分的频率（Hz）；没有信号时为 null。 */
    val peakHz: Float?,
) {
    companion object {
        /** 没有频谱（没有信号、或者有效采样还不够一次 FFT）。共用一个实例，连续几帧为空时界面不用重画。 */
        val EMPTY = SpectrumBars(FloatArray(SoundMath.SPECTRUM_BANDS), -1, null)
    }
}

/**
 * 一帧（约 20 ms）的分析结果。电平都是近似的 A 计权声级，单位 dB(A)：按音源的标称灵敏度换算，
 * 再加上用户校准偏移（[SoundAnalyzer.userCalibrationDb]，没校准时为 0）。
 *
 * - [levelDb]：这一帧结束时的 LAF（A 计权、Fast 时间计权，τ = 125 ms）。这一帧是数字静音时为 null。
 * - [minDb] / [maxDb]：打开页面以来 LAF 的最小 / 最大，逐个采样比较；
 *   每次起步（刚打开、静音或断档之后）的头 [SoundAnalyzer.MIN_MAX_SETTLE_SECONDS] 不计。
 * - [leqDb]：打开页面以来的 LAeq，A 计权信号的能量平均。
 *
 * 统计不含数字静音的帧；还没有数据时是 NaN（最小 / 最大在头 0.1 秒里也是 NaN）。
 */
data class SoundMeasurement(
    val levelDb: Float?,
    val minDb: Float,
    val leqDb: Float,
    val maxDb: Float,
    /** 最近约 1 秒内出现过接近满幅的采样（看原始信号）。 */
    val clipping: Boolean,
    /** 原始信号（不计权）的频谱。 */
    val spectrum: SpectrumBars,
    /**
     * 数字静音已经持续了一会儿（[SoundAnalyzer.NO_SIGNAL_HOLD_SECONDS]），页面这时说明原因。
     * 刚打开麦克风时开头几帧常是全 0，只有一两帧的静音不算，免得提示一闪而过。
     */
    val noSignal: Boolean = levelDb == null,
)

/**
 * 声级计的分析：每来一帧麦克风采样就出一次结果（48 kHz 下每帧 960 个采样、20 ms，约每秒 50 次）。
 *
 * - 读数：A 计权（[AWeightingFilter]）→ Fast 指数时间计权 → 加上音源偏移，得到 LAF。
 *   最小 / 最大取 LAF，平均是 LAeq。直流偏移、次声和低频轰鸣被 A 计权滤掉或大幅削弱，不会把读数抬高。
 * - 原始信号（不计权）上做：削波检测、数字静音检测、频谱（最近 4096 个有效采样的 FFT，每帧一次）。
 *
 * 有状态、不是线程安全的：同一时间只能在一个线程里调用 [process]（ViewModel 里在收麦克风帧的那一条上，一帧接一帧地调）。
 * 统计（最小 / 平均 / 最大）从创建开始一直累计，对应「这次打开页面」。每帧只分配发布出去的那份结果
 * （结果对象和 28 个柱高），FFT 和滤波都复用缓冲。
 */
class SoundAnalyzer {
    /**
     * 用户校准偏移（dB），加在音源的标称偏移上（[SoundMath.levelOffset]）。偏移按音源分别保存（[SoundCalibration]），
     * ViewModel 在每一帧之前按这一帧的音源设好。
     * 统计都在能量域里记，改这个值时当前读数和已有的最小 / 平均 / 最大一起平移，不用清空。
     */
    @Volatile
    var userCalibrationDb: Float = 0f

    /**
     * 要不要算频谱。频谱只给画面看，画面看不见的时候（锁屏、切到别的应用后接着录制）关掉，每帧少一次 FFT。
     * 读数、统计和削波照算，采样也照收；关着的时候 [SoundMeasurement.spectrum] 给最后算出来的那一份，
     * 再打开时下一帧就是新的。
     */
    @Volatile
    var spectrumWanted: Boolean = true

    /**
     * 最近一次 [process] 那一帧的 A 计权采样平方和；数字静音的帧为 0。
     * 「对比」时用它攒 LAeq（[LeqCapture]），和 [process] 在同一个线程上、紧接着读。
     */
    var lastFrameSumOfSquares: Double = 0.0
        private set

    /** 最近一次 [process] 那一帧计入 LAeq 的采样数；数字静音的帧为 0。 */
    var lastFrameSamples: Int = 0
        private set

    private var audioSource = MicAudioSource.VOICE_RECOGNITION
    private var stats = LevelStatistics()

    private var sampleRate = 0
    private lateinit var aWeighting: AWeightingFilter
    private var fastAlpha = 0.0

    /** LAF 的均方。[weightingRunning] 为 false 时，下一个有效帧重新起步（见 [process]）。 */
    private var fastMeanSquare = 0.0
    private var weightingRunning = false

    /** 起步时需用后半帧的均方初始化 Fast。只保留这一段，后续连续采样不再读写它。 */
    private var weighted = DoubleArray(0)

    /** 起步后还要跳过多少个采样才开始记最小 / 最大。 */
    private var settleSamplesLeft = 0L
    private var settleSamples = 0L

    private var clipHoldSamples = 0L
    private var samplesSinceClip = 0L
    private var noSignalHoldSamples = 0L
    private var silentSamples = 0L
    private var lastTimestampNanos = NO_TIMESTAMP

    // 频谱：最近 FFT_SIZE 个 **有效** 采样的环形缓冲（数字静音的帧不放进来）
    private val spectrum = PowerSpectrum(SoundMath.FFT_SIZE)
    private val power = DoubleArray(SoundMath.FFT_SIZE / 2)
    private val edges = SoundMath.logBandEdges()
    private lateinit var plan: SoundMath.BandPlan
    private val bands = DoubleArray(SoundMath.SPECTRUM_BANDS)
    private val ring = FloatArray(SoundMath.FFT_SIZE)
    private var ringPos = 0
    private var ringFilled = 0
    private var lastSpectrum = SpectrumBars.EMPTY

    /**
     * 加入一帧采样，返回这一帧之后的结果。帧长不限（麦克风每帧 20 ms）。
     *
     * 返回 null 的情况：空帧、采样率低于 [AWeightingFilter.MIN_SAMPLE_RATE_HZ]、
     * 时间戳不比上一帧新（重新订阅时重放的旧帧，已经算过了）。
     *
     * @param timestampNanos 这一帧的时间戳（`elapsedRealtimeNanos`），不知道时传 [NO_TIMESTAMP]。
     *   和上一帧隔了 [MAX_FRAME_GAP_NANOS] 以上（例如退到后台又回来），说明采样不连续：
     *   滤波器、时间计权和频谱缓冲从头起步，统计保留。
     */
    fun process(
        samples: FloatArray,
        sampleRateHz: Int,
        source: MicAudioSource = MicAudioSource.VOICE_RECOGNITION,
        timestampNanos: Long = NO_TIMESTAMP,
    ): SoundMeasurement? {
        if (samples.isEmpty() || sampleRateHz < AWeightingFilter.MIN_SAMPLE_RATE_HZ) return null
        var gap = false
        if (timestampNanos != NO_TIMESTAMP) {
            val last = lastTimestampNanos
            if (last != NO_TIMESTAMP) {
                if (timestampNanos <= last) return null
                gap = timestampNanos - last > MAX_FRAME_GAP_NANOS
            }
            lastTimestampNanos = timestampNanos
        }
        if (source != audioSource) {
            // 换了音源（例如重试后退到了另一个音源）：灵敏度不同，之前的统计不能和之后的混在一起
            audioSource = source
            stats = LevelStatistics()
            configure(sampleRateHz)
        } else if (sampleRateHz != sampleRate) {
            configure(sampleRateHz)
        } else if (gap) {
            restart()
        }

        // 1. 原始信号：直流、交流功率、削波
        val n = samples.size
        var sum = 0.0
        var sumOfSquares = 0.0
        var clipped = false
        for (s in samples) {
            val x = s.toDouble()
            sum += x
            sumOfSquares += x * x
            if (s >= SoundMath.CLIP_THRESHOLD || s <= -SoundMath.CLIP_THRESHOLD) clipped = true
        }
        samplesSinceClip = if (clipped) 0L else min(samplesSinceClip + n, clipHoldSamples)
        val clipping = samplesSinceClip < clipHoldSamples
        val mean = sum / n
        val variance = (sumOfSquares / n - mean * mean).coerceAtLeast(0.0)

        lastFrameSumOfSquares = 0.0
        lastFrameSamples = 0
        if (!SoundMath.hasSignal(variance)) {
            // 数字静音：不给读数、不计入统计、频谱为空；声音回来时滤波和时间计权从头起步
            silentSamples = min(silentSamples + n, noSignalHoldSamples)
            restartWeighting()
            lastSpectrum = SpectrumBars.EMPTY
            return measurement(
                levelMeanSquare = Double.NaN,
                clipping = clipping,
                spectrum = SpectrumBars.EMPTY,
                noSignal = silentSamples >= noSignalHoldSamples,
            )
        }
        silentSamples = 0L

        // 2. A 计权。起步时滤波器按第一个采样的稳态起步：当作之前一直是这个值，
        // 直流偏移不会激起阶跃响应（不用整帧的均值：低频信号在一帧里的均值不是直流）
        val filter = aWeighting
        var weightedSum = 0.0
        var e = fastMeanSquare
        val skip = min(settleSamplesLeft, n.toLong()).toInt()
        settleSamplesLeft -= skip
        val alpha = fastAlpha
        var lowest = Double.POSITIVE_INFINITY
        var highest = Double.NEGATIVE_INFINITY

        // 3. Fast 时间计权。连续采样时和 A 计权一起逐点算，保留平方和与极值的顺序。
        if (weightingRunning) {
            for (i in samples.indices) {
                val y = filter.process(samples[i].toDouble())
                val square = y * y
                weightedSum += square
                e += alpha * (square - e)
                if (i >= skip) {
                    if (e < lowest) lowest = e
                    if (e > highest) highest = e
                }
            }
        } else {
            // 起步不用从零爬升。先把滤波器建立起来，再以这一帧后半段的均方初始化 LAF。
            filter.settle(samples[0].toDouble())
            val start = n / 2
            if (weighted.size < n - start) weighted = DoubleArray(n - start)
            var energy = 0.0
            for (i in samples.indices) {
                val y = filter.process(samples[i].toDouble())
                val square = y * y
                weightedSum += square
                if (i >= start) {
                    weighted[i - start] = square
                    energy += square
                }
            }
            e = energy / (n - start)
            for (i in start until n) {
                e += alpha * (weighted[i - start] - e)
                if (i >= skip) {
                    if (e < lowest) lowest = e
                    if (e > highest) highest = e
                }
            }
            weightingRunning = true
        }
        // 只有极值要跳过起步后的稳定期，平均（LAeq）仍计入每个有效采样。
        fastMeanSquare = e
        val tracked = lowest <= highest
        stats.add(weightedSum, n, if (tracked) lowest else Double.NaN, if (tracked) highest else Double.NaN)
        lastFrameSumOfSquares = weightedSum
        lastFrameSamples = n
        pushToRing(samples)
        if (spectrumWanted) lastSpectrum = computeSpectrum()
        return measurement(levelMeanSquare = e, clipping = clipping, spectrum = lastSpectrum, noSignal = false)
    }

    /** 组装结果。[levelMeanSquare] 为 NaN 表示这一帧没有读数。 */
    private fun measurement(levelMeanSquare: Double, clipping: Boolean, spectrum: SpectrumBars, noSignal: Boolean): SoundMeasurement {
        val offset = SoundMath.levelOffset(audioSource, userCalibrationDb)
        return SoundMeasurement(
            levelDb = if (levelMeanSquare.isNaN()) null else SoundMath.levelDb(levelMeanSquare, offset),
            minDb = SoundMath.levelDb(stats.minMeanSquare, offset),
            leqDb = SoundMath.levelDb(stats.leqMeanSquare, offset),
            maxDb = SoundMath.levelDb(stats.maxMeanSquare, offset),
            clipping = clipping,
            spectrum = spectrum,
            noSignal = noSignal,
        )
    }

    private fun pushToRing(samples: FloatArray) {
        val size = ring.size
        // 只有最后 size 个采样留得下来
        var from = (samples.size - size).coerceAtLeast(0)
        var remaining = samples.size - from
        while (remaining > 0) {
            val chunk = min(remaining, size - ringPos)
            System.arraycopy(samples, from, ring, ringPos, chunk)
            ringPos = (ringPos + chunk) % size
            ringFilled = min(size, ringFilled + chunk)
            from += chunk
            remaining -= chunk
        }
    }

    private fun computeSpectrum(): SpectrumBars {
        val n = ring.size
        if (ringFilled < n) return SpectrumBars.EMPTY
        spectrum.computeRing(ring, ringPos, 0f, power)
        val binHz = sampleRate.toFloat() / n
        plan.read(power, bands)
        val heights = FloatArray(bands.size) { SoundMath.bandHeight(bands[it]) }
        val peak = SoundMath.argMax(bands)
        val silent = peak < 0 || heights[peak] <= 0f
        return SpectrumBars(
            heights = heights,
            peakIndex = if (silent) -1 else peak,
            peakHz = if (silent) null else SoundMath.peakFrequencyInBand(power, binHz, edges[peak], edges[peak + 1]),
        )
    }

    /** 采样率或音源变了：按新采样率重新设计滤波器，所有按采样计的常数跟着换。 */
    private fun configure(sampleRateHz: Int) {
        sampleRate = sampleRateHz
        plan = SoundMath.BandPlan(power.size, sampleRateHz.toFloat() / ring.size, edges)
        aWeighting = AWeightingFilter(sampleRateHz)
        fastAlpha = SoundMath.timeWeightingCoefficient(sampleRateHz)
        clipHoldSamples = (sampleRateHz * CLIP_HOLD_SECONDS).toLong()
        noSignalHoldSamples = (sampleRateHz * NO_SIGNAL_HOLD_SECONDS).toLong()
        settleSamples = (sampleRateHz * MIN_MAX_SETTLE_SECONDS).toLong()
        restart()
    }

    /** 采样不连续：滤波、时间计权、频谱缓冲从头起步，削波和静音的计时清零。统计保留。 */
    private fun restart() {
        restartWeighting()
        ringPos = 0
        ringFilled = 0
        lastSpectrum = SpectrumBars.EMPTY
        samplesSinceClip = clipHoldSamples
        silentSamples = 0L
    }

    /** 下一个有效帧起，滤波和时间计权从头起步，最小 / 最大重新等待 [MIN_MAX_SETTLE_SECONDS]。 */
    private fun restartWeighting() {
        weightingRunning = false
        settleSamplesLeft = settleSamples
    }

    companion object {
        /** 起步后这么久之内的 LAF 不计入最小 / 最大（滤波器的建立时间、麦克风的渐入）。 */
        const val MIN_MAX_SETTLE_SECONDS = 0.1

        /** 削波提示至少保留约 1 秒，否则一闪而过看不清。 */
        const val CLIP_HOLD_SECONDS = 1.0

        /** 数字静音持续这么久才算「没有收到声音信号」。 */
        const val NO_SIGNAL_HOLD_SECONDS = 0.5

        /** 相邻两帧的时间戳差超过它，就当作采样不连续（麦克风每帧 20 ms，系统缓冲约 200 ms）。 */
        const val MAX_FRAME_GAP_NANOS = 300_000_000L

        /** 不知道帧的时间戳。 */
        const val NO_TIMESTAMP = Long.MIN_VALUE
    }
}
