package dev.toolbox.feature.altitude

/**
 * 由气压高度算垂直速度（米 / 秒，向上为正）：取最近 [windowNanos] 内的气压高度，最小二乘拟合一条直线，斜率就是垂直速度。
 *
 * 这相当于先低通、再求导：单个读数的噪声（气压计约 0.01–0.03 hPa，合 0.1–0.25 m）在窗口里被平均掉，
 * 25 Hz、4 秒窗口时斜率的噪声约 0.02 m/s；代价是读数比真实变化晚约半个窗口（2 秒）。
 * 直接对相邻两个读数求差会把噪声放大成每秒几米的跳动，不能用。
 *
 * - 时间倒退、或两条读数间隔超过 [maxGapNanos]（退到后台、传感器停过）时清空重来，不把间隔两边连成一条线。
 * - 窗口里读数跨度不到 [minSpanNanos] 或少于 [MIN_SAMPLES] 条时还没有结果（返回 null）。
 * - 非有限值不进窗口。
 *
 * 不是线程安全的，每个读数流一个。纯计算，单元测试覆盖。
 */
class VerticalSpeedEstimator(
    private val windowNanos: Long = DEFAULT_WINDOW_NANOS,
    private val minSpanNanos: Long = DEFAULT_MIN_SPAN_NANOS,
    private val maxGapNanos: Long = DEFAULT_MAX_GAP_NANOS,
) {
    // 窗口放在两块连续的数组里，避免两个队列一条样本装箱两次。
    // 空间用完时至少留下半块给新样本，不在每次窗口移动时搬动数据。
    private var times = LongArray(32)
    private var heights = DoubleArray(32)
    private var head = 0
    private var end = 0

    /** 最近一次算出的垂直速度；还没有时为 null。 */
    var value: Double? = null
        private set

    /** 输入一条气压高度（米），返回当前的垂直速度。 */
    fun update(timestampNanos: Long, altitudeMeters: Double): Double? {
        if (!altitudeMeters.isFinite()) return value
        if (head < end) {
            val last = times[end - 1]
            // 系统只改精度时会重发同一次测量。不重复计入，也不破坏已经积累的窗口。
            if (last == timestampNanos && heights[end - 1] == altitudeMeters) return value
            if (timestampNanos <= last || timestampNanos - last > maxGapNanos) reset()
        }
        while (end - head >= MIN_SAMPLES && timestampNanos - times[head] > windowNanos) head++
        if (end == times.size) {
            val n = end - head
            val capacity = if (n * 2 >= end) end * 2 else end
            val t = if (capacity == end) times else LongArray(capacity)
            val h = if (capacity == end) heights else DoubleArray(capacity)
            times.copyInto(t, 0, head, end)
            heights.copyInto(h, 0, head, end)
            times = t
            heights = h
            head = 0
            end = n
        }
        times[end] = timestampNanos
        heights[end++] = altitudeMeters
        value = slope()
        return value
    }

    fun reset() {
        head = 0
        end = 0
        value = null
    }

    /** 最小二乘斜率（米 / 秒）。时间以窗口第一条为零点、换成秒，避免大数相减丢精度。 */
    private fun slope(): Double? {
        val n = end - head
        if (n < MIN_SAMPLES || times[end - 1] - times[head] < minSpanNanos) return null
        val t0 = times[head]
        var meanT = 0.0
        var meanH = 0.0
        for (i in head until end) {
            meanT += (times[i] - t0) / 1e9
            meanH += heights[i]
        }
        meanT /= n
        meanH /= n
        var sxy = 0.0
        var sxx = 0.0
        for (i in head until end) {
            val dt = (times[i] - t0) / 1e9 - meanT
            sxy += dt * (heights[i] - meanH)
            sxx += dt * dt
        }
        return if (sxx > 0.0) sxy / sxx else null
    }

    companion object {
        const val DEFAULT_WINDOW_NANOS = 4_000_000_000L
        const val DEFAULT_MIN_SPAN_NANOS = 1_500_000_000L
        /** 有的气压计（「变了才报」或省电档）一秒左右才报一次，间隔阈值留到 2.5 秒。 */
        const val DEFAULT_MAX_GAP_NANOS = 2_500_000_000L
        const val MIN_SAMPLES = 3
    }
}
