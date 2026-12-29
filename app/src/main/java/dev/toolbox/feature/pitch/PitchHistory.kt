package dev.toolbox.feature.pitch

/**
 * 最近 10 秒的音高曲线：每帧一个点，旧的在前；没有声音的帧是 NaN（曲线在那里断开）。
 * 不比较内容：只要里面有点，每次输出都是新的一份；一个点都没有时总是 [EMPTY] 这同一份，图不用跟着重画。
 */
class PitchCurve(val values: FloatArray) {
    /** 里面有没有点。 */
    val traced: Boolean = values.any { !it.isNaN() }

    companion object {
        val EMPTY = PitchCurve(FloatArray(PitchHistory.TRACE_POINTS) { Float.NaN })
    }
}

/** [PitchHistory] 每帧的输出：曲线和它该用的纵轴。 */
class PitchHistorySnapshot(val curve: PitchCurve, val window: CurveWindow)

/**
 * 把 [PitchAnalyzer] 每帧（20 ms）的基频估计整理成音高曲线。
 *
 * - 连着三个有声帧取中位数再画，单独一帧的倍频错误不上曲线。断开超过 [RECENT_RESET_SECONDS] 后从头取。
 * - 曲线不做平滑。
 *
 * 有状态，不是线程安全的：调用方保证同一时间只有一个线程在用。
 */
class PitchHistory {
    private val trace = FloatArray(TRACE_POINTS) { Float.NaN }
    private var traceHead = 0

    /** [trace] 里的点从小到大排好，纵轴按它取。 */
    private val traceSorted = SortedWindow(TRACE_POINTS)

    private val recent = ArrayDeque<Double>(3)
    private var unvoicedSeconds = 0.0

    private var window = CurveWindow.SPEECH

    fun update(frame: PitchFrame): PitchHistorySnapshot {
        val hz = frame.estimate?.frequencyHz?.takeIf { frame.status == PitchFrameStatus.PITCHED }
        val point = if (hz != null) onVoiced(hz) else onUnvoiced(frame.seconds)
        push(point?.toFloat() ?: Float.NaN)
        return snapshot()
    }

    /** 当前的输出（清空后、暂停时给界面用）。 */
    fun snapshot(): PitchHistorySnapshot {
        window = CurveMath.window(traceSorted.values, traceSorted.size, window)
        val curve = if (traceSorted.size == 0) PitchCurve.EMPTY else PitchCurve(ordered())
        return PitchHistorySnapshot(curve, window)
    }

    fun clear() {
        trace.fill(Float.NaN)
        traceHead = 0
        traceSorted.clear()
        recent.clear()
        unvoicedSeconds = 0.0
        window = CurveWindow.SPEECH
    }

    /** 曲线的末尾接上一个点，最老的那个出去。 */
    private fun push(point: Float) {
        val gone = trace[traceHead]
        if (!gone.isNaN()) traceSorted.remove(gone.toDouble())
        if (!point.isNaN()) traceSorted.add(point.toDouble())
        trace[traceHead] = point
        traceHead = (traceHead + 1) % TRACE_POINTS
    }

    /** 环形缓冲按时间顺序展开。 */
    private fun ordered(): FloatArray {
        val out = FloatArray(TRACE_POINTS)
        trace.copyInto(out, 0, traceHead, TRACE_POINTS)
        trace.copyInto(out, TRACE_POINTS - traceHead, 0, traceHead)
        return out
    }

    private fun onVoiced(hz: Double): Double {
        if (unvoicedSeconds > RECENT_RESET_SECONDS) recent.clear()
        unvoicedSeconds = 0.0
        if (recent.size == 3) recent.removeFirst()
        recent.addLast(hz)
        return median(recent)
    }

    private fun onUnvoiced(seconds: Double): Double? {
        unvoicedSeconds += seconds
        return null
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

        const val RECENT_RESET_SECONDS = 0.1
    }
}
