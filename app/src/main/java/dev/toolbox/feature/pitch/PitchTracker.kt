package dev.toolbox.feature.pitch

import dev.toolbox.core.measure.DisplayHysteresis
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 页面上显示的一次读数（已经平滑、防跳）。
 *
 * @property frequencyHz 显示的频率（按显示精度做过回差）。
 * @property midi 显示的音（MIDI 编号，带回差：越过两个音的分界再多 [PitchTracker.NOTE_HYSTERESIS_CENTS] 才换）。
 * @property cents 平滑后的偏差（音分，相对 [midi]），偏差条用，连续变化。
 * @property centsShown 显示的偏差（整数音分，带回差）。
 * @property clarity 显示的清晰度 0..1（按百分之一做过回差）。
 */
data class PitchReading(
    val frequencyHz: Double,
    val midi: Int,
    val cents: Double,
    val centsShown: Int,
    val clarity: Float,
) {
    /** 换了参考音高（锁定时）：按新参考重新取最接近的音和偏差。 */
    fun withReference(referenceHz: Double): PitchReading {
        val note = PitchMath.nearestMidi(frequencyHz, referenceHz) ?: return this
        val c = PitchMath.centsFrom(frequencyHz, note, referenceHz)
        return copy(midi = note, cents = c, centsShown = c.roundToInt())
    }
}

/** 页面上该说的状态。 */
enum class PitchStatus {
    /** 还没开始，或刚开始在攒数据。 */
    WAITING,

    /** 麦克风送来的是完全的静音。 */
    NO_SIGNAL,

    /** 声音太小。 */
    QUIET,

    /** 有声音，但没有明确的音高。 */
    UNCLEAR,

    /** 有读数。 */
    PITCHED,
}

/** [PitchTracker] 每帧的输出：读数（没有时为 null）和状态。 */
data class PitchOutput(val reading: PitchReading?, val status: PitchStatus)

/**
 * 把每帧的基频估计变成稳定的读数：
 *
 * - **去掉偶发的错误**：最近三帧的估计取中值（在音分上），偶尔一帧跳到高八度、低八度不会显示出来；
 *   新的音要连续两帧一致才出现（约 40 ms）。
 * - **平滑**：在音分（对数频率）上做时间常数 [SMOOTHING_SECONDS] 的指数平滑；和当前值差超过 [SNAP_CENTS]
 *   （换了一个音）时直接跳过去，不慢慢滑。
 * - **音名回差**：音高在两个音的分界附近抖时，越过分界再多 [NOTE_HYSTERESIS_CENTS] 才换音名。
 * - **显示回差**：频率、偏差、清晰度的最后一位用 [DisplayHysteresis]，边界上不闪。
 * - **保持**：声音停了（太小、不清晰）之后读数再留 [HOLD_SECONDS]，拨弦的尾音、换气不会让读数一闪而灭。
 * - **状态**：没有读数时说「太小」还是「不清晰」，按最近约 0.4 秒里哪种多，不逐帧跳。
 *
 * 参考音高 [referenceHz] 可以随时改（页面线程写、分析线程读），下一帧起按新参考取音名。
 * 有状态，不是线程安全的：[update] 只在一个线程里调用。
 */
class PitchTracker {
    @Volatile
    var referenceHz: Double = 440.0

    /** 最近三帧有音高的估计（绝对音分：1200·log2(f)）。 */
    private val recent = ArrayDeque<Double>(3)
    private var smoothed = Double.NaN
    private var smoothedClarity = Double.NaN
    private var midi: Int? = null
    private var usedReference = Double.NaN
    private var sinceValid = Double.POSITIVE_INFINITY
    private var gap = 0.0

    private val hzFine = DisplayHysteresis(0.1f)
    private val hzCoarse = DisplayHysteresis(1f)
    private val centsHysteresis = DisplayHysteresis(1f)
    private val clarityHysteresis = DisplayHysteresis(1f)

    /** 最近一段时间每帧的状态，没有读数时按它决定说什么。 */
    private val statusWindow = ArrayDeque<PitchFrameStatus>(STATUS_WINDOW_FRAMES)

    fun update(frame: PitchFrame): PitchOutput {
        rememberStatus(frame.status)
        val estimate = frame.estimate
        if (frame.status == PitchFrameStatus.PITCHED && estimate != null) {
            onPitched(estimate, frame.seconds)
        } else {
            gap += frame.seconds
            sinceValid += frame.seconds
            if (gap > RECENT_RESET_SECONDS) recent.clear()
            if (sinceValid > HOLD_SECONDS) clearReading()
        }
        // 数字静音立刻说（分析那边已经等了半秒）；其余按最近一段时间的多数
        if (frame.status == PitchFrameStatus.NO_SIGNAL) clearReading()
        val reading = currentReading()
        val status = when {
            reading != null -> PitchStatus.PITCHED
            frame.status == PitchFrameStatus.NO_SIGNAL -> PitchStatus.NO_SIGNAL
            else -> quietOrUnclear()
        }
        return PitchOutput(reading, status)
    }

    /** 从头开始（锁定后继续、重新打开麦克风）。 */
    fun reset() {
        recent.clear()
        statusWindow.clear()
        clearReading()
        gap = 0.0
    }

    private fun onPitched(estimate: PitchEstimate, seconds: Double) {
        val c = absoluteCents(estimate.frequencyHz)
        if (gap > RECENT_RESET_SECONDS) recent.clear()
        gap = 0.0
        recent.addLast(c)
        while (recent.size > 3) recent.removeFirst()
        val candidate = when (recent.size) {
            3 -> median(recent[0], recent[1], recent[2])
            2 -> if (abs(recent[0] - recent[1]) <= PAIR_AGREEMENT_CENTS) (recent[0] + recent[1]) / 2 else null
            else -> null
        } ?: if (!smoothed.isNaN() && abs(c - smoothed) <= PAIR_AGREEMENT_CENTS) c else null
        if (candidate == null) {
            sinceValid += seconds
            if (sinceValid > HOLD_SECONDS) clearReading()
            return
        }
        val alpha = 1.0 - exp(-seconds / SMOOTHING_SECONDS)
        if (smoothed.isNaN() || abs(candidate - smoothed) > SNAP_CENTS) {
            smoothed = candidate
            smoothedClarity = estimate.clarity.toDouble()
        } else {
            smoothed += alpha * (candidate - smoothed)
            smoothedClarity += alpha * (estimate.clarity - smoothedClarity)
        }
        sinceValid = 0.0
    }

    private fun currentReading(): PitchReading? {
        if (smoothed.isNaN()) return null
        val ref = referenceHz
        if (ref != usedReference) {
            usedReference = ref
            midi = null
        }
        val midiFloat = PitchMath.A4_MIDI + (smoothed - absoluteCents(ref)) / 100.0
        val current = midi
        val note = if (current == null || abs(midiFloat - current) * 100.0 > 50.0 + NOTE_HYSTERESIS_CENTS) {
            centsHysteresis.reset()
            midiFloat.roundToInt().also { midi = it }
        } else {
            current
        }
        val cents = (midiFloat - note) * 100.0
        val hz = 2.0.pow(smoothed / 1200.0)
        val shownHz = (if (hz < 1000.0) hzFine else hzCoarse).apply(hz.toFloat()).toDouble()
        return PitchReading(
            frequencyHz = shownHz,
            midi = note,
            cents = cents,
            centsShown = centsHysteresis.apply(cents.toFloat()).roundToInt(),
            clarity = clarityHysteresis.apply((smoothedClarity * 100.0).toFloat()) / 100f,
        )
    }

    private fun clearReading() {
        smoothed = Double.NaN
        smoothedClarity = Double.NaN
        midi = null
        sinceValid = Double.POSITIVE_INFINITY
        hzFine.reset()
        hzCoarse.reset()
        centsHysteresis.reset()
        clarityHysteresis.reset()
    }

    private fun rememberStatus(status: PitchFrameStatus) {
        statusWindow.addLast(status)
        while (statusWindow.size > STATUS_WINDOW_FRAMES) statusWindow.removeFirst()
    }

    private fun quietOrUnclear(): PitchStatus {
        var quiet = 0
        var unclear = 0
        for (s in statusWindow) {
            when (s) {
                PitchFrameStatus.QUIET, PitchFrameStatus.NO_SIGNAL -> quiet++
                PitchFrameStatus.UNCLEAR, PitchFrameStatus.PITCHED -> unclear++
                PitchFrameStatus.FILLING -> Unit
            }
        }
        return when {
            quiet == 0 && unclear == 0 -> PitchStatus.WAITING
            unclear > quiet -> PitchStatus.UNCLEAR
            else -> PitchStatus.QUIET
        }
    }

    companion object {
        /** 音分上的平滑时间常数（秒）。 */
        const val SMOOTHING_SECONDS = 0.1

        /** 和当前值差这么多音分以上就是换了音，直接跳过去。 */
        const val SNAP_CENTS = 60.0

        /** 只有两帧时，两者相差不超过这么多音分才算一致。 */
        const val PAIR_AGREEMENT_CENTS = 35.0

        /** 越过两个音的分界（±50 音分）再多这么多才换音名。 */
        const val NOTE_HYSTERESIS_CENTS = 10.0

        /** 声音停了以后读数保留多久（秒）。 */
        const val HOLD_SECONDS = 0.5

        /** 中间断了这么久（秒），之前的几帧不再和之后的一起取中值。 */
        const val RECENT_RESET_SECONDS = 0.1

        /** 没有读数时，按最近这么多帧（20 ms 一帧，约 0.4 秒）决定说「太小」还是「不清晰」。 */
        const val STATUS_WINDOW_FRAMES = 20

        private val LN2 = ln(2.0)

        /** 频率 → 绝对音分（1200·log2(f)），平滑在这个尺度上做。 */
        internal fun absoluteCents(hz: Double): Double = 1200.0 * ln(hz) / LN2

        private fun median(a: Double, b: Double, c: Double): Double = maxOf(minOf(a, b), minOf(maxOf(a, b), c))
    }
}
