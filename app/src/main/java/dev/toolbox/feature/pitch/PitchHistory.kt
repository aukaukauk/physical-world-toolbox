package dev.toolbox.feature.pitch

/**
 * 统计值：最近 [CurveMath.STATS_SECONDS] 秒有声帧的中位数和常用范围（第 10 到第 90 个百分位）。
 *
 * @property voicedSeconds 统计用到的有声时长。
 */
data class PitchStats(
    val medianHz: Double,
    val lowHz: Double,
    val highHz: Double,
    val voicedSeconds: Double,
)

/**
 * 最近 10 秒的音高曲线：每帧一个点，旧的在前；没有声音的帧是 NaN（曲线在那里断开）。
 * 不比较内容：每次输出都是新的一份。
 */
class PitchCurve(val values: FloatArray) {
    companion object {
        val EMPTY = PitchCurve(FloatArray(PitchHistory.TRACE_POINTS) { Float.NaN })
    }
}

/** [PitchHistory] 每帧的输出：曲线、它该用的纵轴、统计（有声时长不够时为 null）。 */
class PitchHistorySnapshot(val curve: PitchCurve, val window: CurveWindow, val stats: PitchStats?)

/**
 * 把 [PitchAnalyzer] 每帧（20 ms）的基频估计整理成音高曲线和统计。
 *
 * - 连着三个有声帧取中位数再画，单独一帧的倍频错误不上曲线。断开超过 [RECENT_RESET_SECONDS] 后从头取。
 * - 曲线和统计都不做平滑；统计只在收到新的有声帧时重算。
 *
 * 有状态，不是线程安全的：调用方保证同一时间只有一个线程在用。
 */
class PitchHistory {
    private val trace = FloatArray(TRACE_POINTS) { Float.NaN }
    private var traceHead = 0

    private val recent = ArrayDeque<Double>(3)
    private var unvoicedSeconds = 0.0

    private var window = CurveWindow.SPEECH

    private val voiced = DoubleArray(STATS_POINTS)
    private var voicedHead = 0
    private var voicedCount = 0
    private val sortScratch = DoubleArray(STATS_POINTS)
    private var voicedSecondsTotal = 0.0
    private var stats: PitchStats? = null

    fun update(frame: PitchFrame): PitchHistorySnapshot {
        val hz = frame.estimate?.frequencyHz?.takeIf { frame.status == PitchFrameStatus.PITCHED }
        val point = if (hz != null) onVoiced(hz, frame.seconds) else onUnvoiced(frame.seconds)
        trace[traceHead] = point?.toFloat() ?: Float.NaN
        traceHead = (traceHead + 1) % TRACE_POINTS
        return snapshot()
    }

    /** 当前的输出（清空后、暂停时给界面用）。 */
    fun snapshot(): PitchHistorySnapshot {
        val ordered = FloatArray(TRACE_POINTS) { trace[(traceHead + it) % TRACE_POINTS] }
        window = CurveMath.window(ordered, window)
        return PitchHistorySnapshot(PitchCurve(ordered), window, stats)
    }

    fun clear() {
        trace.fill(Float.NaN)
        traceHead = 0
        recent.clear()
        unvoicedSeconds = 0.0
        window = CurveWindow.SPEECH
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

        voiced[voicedHead] = point
        voicedHead = (voicedHead + 1) % STATS_POINTS
        if (voicedCount < STATS_POINTS) voicedCount++
        voicedSecondsTotal = minOf(voicedSecondsTotal + seconds, CurveMath.STATS_SECONDS)
        stats = computeStats()
        return point
    }

    private fun onUnvoiced(seconds: Double): Double? {
        unvoicedSeconds += seconds
        return null
    }

    private fun computeStats(): PitchStats? {
        if (voicedSecondsTotal < CurveMath.MIN_STATS_SECONDS - 1e-6) return null
        System.arraycopy(voiced, 0, sortScratch, 0, voicedCount)
        sortScratch.sort(0, voicedCount)
        return PitchStats(
            medianHz = CurveMath.percentile(sortScratch, 0.5, voicedCount),
            lowHz = CurveMath.percentile(sortScratch, CurveMath.RANGE_LOW_PERCENTILE, voicedCount),
            highHz = CurveMath.percentile(sortScratch, CurveMath.RANGE_HIGH_PERCENTILE, voicedCount),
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

        const val RECENT_RESET_SECONDS = 0.1
    }
}
