package dev.toolbox.feature.altitude

/**
 * 气压趋势曲线的一份快照：时间（毫秒，开机以来，和传感器时间戳同一基准）和该段的平均气压（hPa）。
 * 两段记录之间断开的地方是一个 NaN 点（曲线在那里断线）。
 */
class TrendSnapshot(val times: LongArray, val values: FloatArray) {
    val size: Int get() = times.size
    val isEmpty: Boolean get() = times.isEmpty()

    /** 有数据的时间跨度（毫秒）；不到两个点时为 0。 */
    val spanMillis: Long get() = if (times.size < 2) 0L else times.last() - times.first()

    companion object {
        val EMPTY = TrendSnapshot(LongArray(0), FloatArray(0))
    }
}

/**
 * 气压趋势：把每条气压读数按 [bucketNanos]（默认 10 秒）分段取平均，最多保留 [maxPoints] 段（默认 6 小时）。
 *
 * - 只在页面打开、app 在前台时有读数，所以中间会有空白：两条读数间隔超过 [gapNanos]（默认两段）时插一个 NaN，曲线断开，不把空白连成直线。
 * - 时间倒退（重开机？传感器换了基准）时清空重来。
 * - 当前还没满的那一段也算一个点（取到目前为止的平均），曲线的最右端总是最新的。
 *
 * 不是线程安全的：调用方加锁。纯计算，单元测试覆盖。
 */
class PressureTrend(
    private val bucketNanos: Long = DEFAULT_BUCKET_NANOS,
    private val maxPoints: Int = DEFAULT_MAX_POINTS,
    private val gapNanos: Long = 2 * bucketNanos,
) {
    init {
        require(bucketNanos > 0) { "分段必须为正" }
        require(maxPoints >= 2) { "至少两个点" }
    }

    private val times = ArrayDeque<Long>()
    private val values = ArrayDeque<Float>()

    private var bucketStart = Long.MIN_VALUE
    private var bucketSum = 0.0
    private var bucketCount = 0
    private var lastNanos = Long.MIN_VALUE

    /** 加一条读数（时间戳纳秒，气压 hPa）。非有限值、非正数忽略。返回是否收下。 */
    fun add(timestampNanos: Long, hpa: Float): Boolean {
        if (!hpa.isFinite() || hpa <= 0f) return false
        if (lastNanos != Long.MIN_VALUE && timestampNanos < lastNanos) clear()
        val gap = lastNanos != Long.MIN_VALUE && timestampNanos - lastNanos > gapNanos
        if (bucketCount > 0 && (gap || timestampNanos - bucketStart >= bucketNanos)) closeBucket()
        if (gap && times.isNotEmpty()) push((lastNanos + timestampNanos) / 2, Float.NaN)
        if (bucketCount == 0) bucketStart = timestampNanos
        bucketSum += hpa
        bucketCount++
        lastNanos = timestampNanos
        return true
    }

    private fun closeBucket() {
        push(bucketStart + bucketNanos / 2, (bucketSum / bucketCount).toFloat())
        bucketSum = 0.0
        bucketCount = 0
    }

    private fun push(nanos: Long, value: Float) {
        times.addLast(nanos)
        values.addLast(value)
        while (times.size > maxPoints) {
            times.removeFirst()
            values.removeFirst()
        }
        // 最前面留下的断线点没有意义
        while (values.isNotEmpty() && values.first().isNaN()) {
            times.removeFirst()
            values.removeFirst()
        }
    }

    fun clear() {
        times.clear()
        values.clear()
        bucketSum = 0.0
        bucketCount = 0
        bucketStart = Long.MIN_VALUE
        lastNanos = Long.MIN_VALUE
    }

    /** 当前的曲线：已经结束的各段，加上正在累积的这一段（放在最新读数的时间上）。 */
    fun snapshot(): TrendSnapshot {
        val extra = if (bucketCount > 0) 1 else 0
        val n = times.size + extra
        val t = LongArray(n)
        val v = FloatArray(n)
        for (i in times.indices) {
            t[i] = times[i] / 1_000_000
            v[i] = values[i]
        }
        if (extra == 1) {
            t[n - 1] = maxOf(lastNanos / 1_000_000, if (n >= 2) t[n - 2] + 1 else Long.MIN_VALUE)
            v[n - 1] = (bucketSum / bucketCount).toFloat()
        }
        return TrendSnapshot(t, v)
    }

    companion object {
        const val DEFAULT_BUCKET_NANOS = 10_000_000_000L

        /** 6 小时，每 10 秒一个点。 */
        const val DEFAULT_MAX_POINTS = 6 * 360

        /**
         * 最近 [windowMillis] 内的气压变化（最新减最早，hPa）：数据跨度不够时用全部数据。
         * 返回变化量和实际用到的跨度（毫秒）；有效点不到两个时返回 null。
         */
        fun change(snapshot: TrendSnapshot, windowMillis: Long): Pair<Float, Long>? {
            var last = -1
            for (i in snapshot.size - 1 downTo 0) {
                if (snapshot.values[i].isFinite()) {
                    last = i
                    break
                }
            }
            if (last < 0) return null
            val from = snapshot.times[last] - windowMillis
            var first = -1
            for (i in 0 until last) {
                if (snapshot.values[i].isFinite() && snapshot.times[i] >= from) {
                    first = i
                    break
                }
            }
            if (first < 0) return null
            return (snapshot.values[last] - snapshot.values[first]) to (snapshot.times[last] - snapshot.times[first])
        }
    }
}

/**
 * 一长一短两份 [PressureTrend]：最近 10 分钟每秒一个点，上一层楼看得出形状；更长的每 10 秒一个点，最多 6 小时。
 * 不是线程安全的：调用方加锁。
 */
class TrendHistory {
    private val long = PressureTrend()
    private val recent = PressureTrend(RECENT_BUCKET_NANOS, RECENT_POINTS, gapNanos = 2 * PressureTrend.DEFAULT_BUCKET_NANOS)

    fun add(timestampNanos: Long, hpa: Float) {
        long.add(timestampNanos, hpa)
        recent.add(timestampNanos, hpa)
    }

    /** 10 分钟以内给细的那份，再长给粗的。 */
    fun snapshot(): TrendSnapshot {
        val all = long.snapshot()
        return if (all.spanMillis <= TrendWindow.MIN_10.millis) recent.snapshot() else all
    }

    companion object {
        private const val RECENT_BUCKET_NANOS = 1_000_000_000L

        /** 比 10 分钟多留一点，细的那份不会比粗的先丢掉开头。 */
        private const val RECENT_POINTS = 660
    }
}
