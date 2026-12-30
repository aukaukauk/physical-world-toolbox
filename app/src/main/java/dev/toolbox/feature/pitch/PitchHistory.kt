package dev.toolbox.feature.pitch

/**
 * 最近 10 秒的音高曲线：每帧一个点，旧的在前；没有声音的帧是 NaN（曲线在那里断开）。
 * 不比较内容：只要里面有点，每次输出都是新的一份；一个点都没有时总是 [EMPTY] 这同一份，图不用跟着重画。
 */
class PitchCurve internal constructor(
    private val previous: FloatArray,
    private val current: FloatArray?,
    private val written: Int,
    val traced: Boolean,
) {
    constructor(values: FloatArray) : this(values, null, 0, values.any { !it.isNaN() })

    /** 最近一点。判断末端是否有声不必展开整段。 */
    internal val lastHz: Float get() = if (written == 0) previous.last() else checkNotNull(current)[written - 1]

    /** 连续数组只在调用方确实需要时才创建。 */
    val values: FloatArray
        get() = if (current == null) previous else FloatArray(previous.size).also { copyInto(it) }

    /** 旧段从 [written] 开始，新段只读发布前已经写完的部分。 */
    internal fun copyInto(out: FloatArray) {
        previous.copyInto(out, 0, written)
        current?.copyInto(out, previous.size - written, 0, written)
    }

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
    // 两个十秒段。一个写满才换一个，已写过的位置永不改写，界面留着的旧快照也不会变。
    private var previous = FloatArray(TRACE_POINTS) { Float.NaN }
    private var current = FloatArray(TRACE_POINTS)
    private var written = 0

    /** 窗口里的点从小到大排好，纵轴按它取。 */
    private val traceSorted = SortedWindow(TRACE_POINTS)

    private val recent = DoubleArray(3)
    private var recentCount = 0
    private var unvoicedSeconds = 0.0

    private var window = CurveWindow.SPEECH

    fun update(frame: PitchFrame): PitchHistorySnapshot {
        val estimate = frame.estimate
        val point = if (estimate != null && frame.status == PitchFrameStatus.PITCHED) {
            onVoiced(estimate.frequencyHz).toFloat()
        } else {
            unvoicedSeconds += frame.seconds
            Float.NaN
        }
        push(point)
        return snapshot()
    }

    /** 当前的输出（清空后、暂停时给界面用）。 */
    fun snapshot(): PitchHistorySnapshot {
        window = CurveMath.window(traceSorted.values, traceSorted.size, window)
        val curve = if (traceSorted.size == 0) PitchCurve.EMPTY else PitchCurve(previous, current, written, traced = true)
        return PitchHistorySnapshot(curve, window)
    }

    fun clear() {
        previous = FloatArray(TRACE_POINTS) { Float.NaN }
        current = FloatArray(TRACE_POINTS)
        written = 0
        traceSorted.clear()
        recentCount = 0
        unvoicedSeconds = 0.0
        window = CurveWindow.SPEECH
    }

    /** 曲线的末尾接上一个点，最老的那个出去。 */
    private fun push(point: Float) {
        if (written == TRACE_POINTS) {
            previous = current
            current = FloatArray(TRACE_POINTS)
            written = 0
        }
        val gone = previous[written]
        current[written++] = point
        if (gone.toRawBits() == point.toRawBits()) return
        if (!gone.isNaN()) traceSorted.remove(gone.toDouble())
        if (!point.isNaN()) traceSorted.add(point.toDouble())
    }

    private fun onVoiced(hz: Double): Double {
        if (unvoicedSeconds > RECENT_RESET_SECONDS) recentCount = 0
        unvoicedSeconds = 0.0
        if (recentCount < 3) {
            recent[recentCount++] = hz
            if (recentCount == 1) return hz
            if (recentCount == 2) return (recent[0] + recent[1]) / 2
        } else {
            recent[0] = recent[1]
            recent[1] = recent[2]
            recent[2] = hz
        }
        val a = recent[0]
        val b = recent[1]
        return maxOf(minOf(a, b), minOf(maxOf(a, b), hz))
    }

    companion object {
        /** 每帧 20 ms，曲线 10 秒。 */
        const val TRACE_POINTS = 500

        const val RECENT_RESET_SECONDS = 0.1
    }
}
