package dev.toolbox.feature.voice

import dev.toolbox.feature.pitch.PitchFrame
import dev.toolbox.feature.pitch.PitchFrameStatus
import kotlin.math.exp
import kotlin.math.ln

/**
 * 统计值：最近 [VoiceMath.STATS_SECONDS] 秒有声帧的中位数和常用范围（第 10 到第 90 个百分位）。
 *
 * @property voicedSeconds 统计用到的有声时长。
 */
data class VoiceStats(
    val medianHz: Double,
    val lowHz: Double,
    val highHz: Double,
    val voicedSeconds: Double,
)

/**
 * 最近 [VoiceMath.TRACE_SECONDS] 秒的音高曲线：每帧一个点，旧的在前；没有说话的帧是 NaN（曲线在那里断开）。
 * 不比较内容：每次输出都是新的一份。
 */
class VoiceTrace(val values: FloatArray) {
    companion object {
        val EMPTY = VoiceTrace(FloatArray(VoiceTracker.TRACE_POINTS) { Float.NaN })
    }
}

/** 跟踪器每帧的输出。[currentHz] 为 null 表示这会儿没在说话。 */
class VoiceSnapshot(
    val trace: VoiceTrace,
    val currentHz: Double?,
    val stats: VoiceStats?,
)

/**
 * 把 [dev.toolbox.feature.pitch.PitchAnalyzer] 每帧（20 ms）的基频估计整理成说话的音高曲线和统计。
 *
 * - 只收 [VoiceMath.MIN_HZ]..[VoiceMath.MAX_HZ] 之间的估计；连着三个有声帧取中位数再画，单独一帧的倍频错误不上曲线。
 *   断开超过 [RECENT_RESET_SECONDS] 后从头取。
 * - 当前读数在对数频率上做约 [SMOOTHING_SECONDS] 秒的平滑；不说话后再保留 [HOLD_SECONDS] 秒。
 *   曲线和统计用未平滑的点。
 * - 统计只在收到新的有声帧时重算。
 *
 * 有状态，不是线程安全的：调用方保证同一时间只有一个线程在用。
 */
class VoiceTracker {
    private val trace = FloatArray(TRACE_POINTS) { Float.NaN }
    private var traceHead = 0

    private val recent = ArrayDeque<Double>(3)
    private var unvoicedSeconds = 0.0

    private var smoothedLog: Double? = null
    private var holdLeft = 0.0

    private val voiced = DoubleArray(STATS_POINTS)
    private var voicedHead = 0
    private var voicedCount = 0
    private val sortScratch = DoubleArray(STATS_POINTS)
    private var voicedSecondsTotal = 0.0
    private var stats: VoiceStats? = null

    fun update(frame: PitchFrame): VoiceSnapshot {
        val hz = frame.estimate?.frequencyHz?.takeIf {
            frame.status == PitchFrameStatus.PITCHED && it >= VoiceMath.MIN_HZ && it <= VoiceMath.MAX_HZ
        }
        val point = if (hz != null) onVoiced(hz, frame.seconds) else onUnvoiced(frame.seconds)
        trace[traceHead] = point?.toFloat() ?: Float.NaN
        traceHead = (traceHead + 1) % TRACE_POINTS
        return snapshot()
    }

    /** 当前的输出（清空后、暂停时给界面用）。 */
    fun snapshot(): VoiceSnapshot {
        val ordered = FloatArray(TRACE_POINTS) { trace[(traceHead + it) % TRACE_POINTS] }
        return VoiceSnapshot(
            trace = VoiceTrace(ordered),
            currentHz = smoothedLog?.let { exp(it) },
            stats = stats,
        )
    }

    fun clear() {
        trace.fill(Float.NaN)
        traceHead = 0
        recent.clear()
        unvoicedSeconds = 0.0
        smoothedLog = null
        holdLeft = 0.0
        voicedHead = 0
        voicedCount = 0
        voicedSecondsTotal = 0.0
        stats = null
    }

    private fun onVoiced(hz: Double, seconds: Double): Double {
        if (unvoicedSeconds > RECENT_RESET_SECONDS) recent.clear()
        unvoicedSeconds = 0.0
        if (recent.size == 3) recent.removeFirst()
        recent.addLast(hz)
        val point = median(recent)

        val log = ln(point)
        val previous = smoothedLog
        smoothedLog = if (previous == null) {
            log
        } else {
            previous + (1.0 - exp(-seconds / SMOOTHING_SECONDS)) * (log - previous)
        }
        holdLeft = HOLD_SECONDS

        voiced[voicedHead] = point
        voicedHead = (voicedHead + 1) % STATS_POINTS
        if (voicedCount < STATS_POINTS) voicedCount++
        voicedSecondsTotal = minOf(voicedSecondsTotal + seconds, VoiceMath.STATS_SECONDS)
        stats = computeStats()
        return point
    }

    private fun onUnvoiced(seconds: Double): Double? {
        unvoicedSeconds += seconds
        holdLeft -= seconds
        if (holdLeft <= 0.0) smoothedLog = null
        return null
    }

    private fun computeStats(): VoiceStats? {
        if (voicedSecondsTotal < VoiceMath.MIN_STATS_SECONDS - 1e-6) return null
        System.arraycopy(voiced, 0, sortScratch, 0, voicedCount)
        sortScratch.sort(0, voicedCount)
        return VoiceStats(
            medianHz = VoiceMath.percentile(sortScratch, 0.5, voicedCount),
            lowHz = VoiceMath.percentile(sortScratch, VoiceMath.RANGE_LOW_PERCENTILE, voicedCount),
            highHz = VoiceMath.percentile(sortScratch, VoiceMath.RANGE_HIGH_PERCENTILE, voicedCount),
            voicedSeconds = voicedSecondsTotal,
        )
    }

    private fun median(values: ArrayDeque<Double>): Double = when (values.size) {
        1 -> values[0]
        2 -> (values[0] + values[1]) / 2
        else -> {
            val a = values[0]
            val b = values[1]
            val c = values[2]
            maxOf(minOf(a, b), minOf(maxOf(a, b), c))
        }
    }

    companion object {
        /** 每帧 20 ms，曲线 10 秒。 */
        const val TRACE_POINTS = 500

        /** 统计 60 秒的有声帧。 */
        const val STATS_POINTS = 3000

        const val SMOOTHING_SECONDS = 0.12
        const val HOLD_SECONDS = 0.4
        const val RECENT_RESET_SECONDS = 0.1
    }
}
