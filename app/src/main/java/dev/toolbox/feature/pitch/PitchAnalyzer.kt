package dev.toolbox.feature.pitch

import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.min

/** 这一帧听到的是什么。 */
enum class PitchFrameStatus {
    /** 刚开始（或静音、断档之后），缓冲还没攒够一个窗口。 */
    FILLING,

    /** 数字静音持续了一会儿：麦克风送来的全是同一个数。 */
    NO_SIGNAL,

    /** 有声音，但太小，不估计音高（麦克风自身的噪声、远处的嗡声会给出假的音高）。 */
    QUIET,

    /** 有声音，但不像单一的周期音（噪声、和弦、说话的辅音）。 */
    UNCLEAR,

    /** 测到了基频。 */
    PITCHED,
}

/**
 * 一帧（20 ms）的分析结果。
 *
 * @property estimate 基频估计；只有 [status] 是 [PitchFrameStatus.PITCHED] 时不为 null。
 * @property clarity 清晰度；估计不出周期、太小或静音时为 null。
 * @property seconds 这一帧有多长（秒），平滑和保持按它计时。
 */
data class PitchFrame(
    val status: PitchFrameStatus,
    val estimate: PitchEstimate?,
    val clarity: Float?,
    val seconds: Double,
)

/**
 * 音调侦测的分析：每来一帧麦克风采样，就对最近 [PitchDetector.DEFAULT_WINDOW] 个采样估计一次基频。
 *
 * - 数字静音（[SoundMath.hasSignal]）的帧不进缓冲，并清空缓冲：声音回来时不会拿静音前的旧数据估计。
 *   持续 [NO_SIGNAL_HOLD_SECONDS] 才报 [PitchFrameStatus.NO_SIGNAL]，开麦时开头几帧的全 0 不算。
 * - 太小的声音不估计：窗口的均方根按音源的标称灵敏度换算成近似声压级，低于 [MIN_LEVEL_DB] 算 [PitchFrameStatus.QUIET]。
 *   按音源换算是因为「未处理」和「语音识别」的电平差约 17.6 dB，同一个门限用 dBFS 写会差很多。
 * - 清晰度低于 [MIN_CLARITY] 算 [PitchFrameStatus.UNCLEAR]。
 * - 时间戳不比上一帧新（重新订阅时重放的旧帧）返回 null；和上一帧隔了 [MAX_FRAME_GAP_NANOS] 以上
 *   （退到后台又回来）时清空缓冲。
 *
 * 有状态，不是线程安全的：同一时间只能在一个线程里调用 [process]。
 */
class PitchAnalyzer(windowSize: Int = PitchDetector.DEFAULT_WINDOW) {
    private val detector = PitchDetector(windowSize)
    private val ring = FloatArray(windowSize)
    private val window = FloatArray(windowSize)
    private var ringPos = 0
    private var ringFilled = 0
    private var silentSamples = 0L
    private var lastTimestampNanos = NO_TIMESTAMP
    private var sampleRate = 0

    fun process(
        samples: FloatArray,
        sampleRateHz: Int,
        source: MicAudioSource = MicAudioSource.VOICE_RECOGNITION,
        timestampNanos: Long = NO_TIMESTAMP,
    ): PitchFrame? {
        if (samples.isEmpty() || sampleRateHz <= 0) return null
        if (timestampNanos != NO_TIMESTAMP) {
            val last = lastTimestampNanos
            if (last != NO_TIMESTAMP) {
                if (timestampNanos <= last) return null
                if (timestampNanos - last > MAX_FRAME_GAP_NANOS) reset()
            }
            lastTimestampNanos = timestampNanos
        }
        if (sampleRateHz != sampleRate) {
            sampleRate = sampleRateHz
            reset()
        }
        val n = samples.size
        val seconds = n.toDouble() / sampleRateHz

        var sum = 0.0
        var sumOfSquares = 0.0
        for (s in samples) {
            sum += s
            sumOfSquares += s.toDouble() * s
        }
        val mean = sum / n
        val variance = (sumOfSquares / n - mean * mean).coerceAtLeast(0.0)
        if (!SoundMath.hasSignal(variance)) {
            ringFilled = 0
            ringPos = 0
            silentSamples = min(silentSamples + n, Long.MAX_VALUE / 2)
            val status = if (silentSamples >= NO_SIGNAL_HOLD_SECONDS * sampleRateHz) PitchFrameStatus.NO_SIGNAL else PitchFrameStatus.FILLING
            return PitchFrame(status, null, null, seconds)
        }
        silentSamples = 0L
        push(samples)
        if (ringFilled < ring.size) return PitchFrame(PitchFrameStatus.FILLING, null, null, seconds)

        val size = ring.size
        System.arraycopy(ring, ringPos, window, 0, size - ringPos)
        System.arraycopy(ring, 0, window, size - ringPos, ringPos)
        // 窗口的交流功率 → 近似声压级
        var wSum = 0.0
        var wSquares = 0.0
        for (s in window) {
            wSum += s
            wSquares += s.toDouble() * s
        }
        val wMean = wSum / size
        val wVariance = (wSquares / size - wMean * wMean).coerceAtLeast(0.0)
        val approxSpl = SoundMath.meanSquareToDbfs(wVariance) + SoundMath.splOffset(source)
        if (approxSpl < MIN_LEVEL_DB) return PitchFrame(PitchFrameStatus.QUIET, null, null, seconds)

        val estimate = detector.detect(window, sampleRateHz)
            ?: return PitchFrame(PitchFrameStatus.UNCLEAR, null, null, seconds)
        return if (estimate.clarity >= MIN_CLARITY) {
            PitchFrame(PitchFrameStatus.PITCHED, estimate, estimate.clarity, seconds)
        } else {
            PitchFrame(PitchFrameStatus.UNCLEAR, null, estimate.clarity, seconds)
        }
    }

    /** 清空缓冲（采样不连续）。 */
    private fun reset() {
        ringFilled = 0
        ringPos = 0
        silentSamples = 0L
    }

    private fun push(samples: FloatArray) {
        val size = ring.size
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

    companion object {
        /** 清晰度低于它就不算有明确的音高。乐器和持续的元音一般在 0.9 以上，噪声、和弦明显更低。 */
        const val MIN_CLARITY = 0.8f

        /**
         * 低于这个近似声压级（dB，按音源的标称灵敏度换算，未校准）不估计音高：安静房间的底噪约 30–40 dB，
         * 一米外正常说话约 60 dB，乐器更响。
         */
        const val MIN_LEVEL_DB = 40f

        /** 数字静音持续这么久才报「没有收到声音信号」。 */
        const val NO_SIGNAL_HOLD_SECONDS = 0.5

        /** 相邻两帧的时间戳差超过它，就当作采样不连续。 */
        const val MAX_FRAME_GAP_NANOS = 300_000_000L

        const val NO_TIMESTAMP = Long.MIN_VALUE
    }
}
