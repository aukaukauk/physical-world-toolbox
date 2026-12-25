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

    /**
     * 曲线横轴的长度（毫秒）：正好放下全部数据，随时间一点点变长，曲线始终铺满，不分档跳变。
     * 最开始的 [MIN_WINDOW_MILLIS] 内从右边长出来。
     */
    val windowMillis: Long get() = spanMillis.coerceAtLeast(MIN_WINDOW_MILLIS)

    companion object {
        const val MIN_WINDOW_MILLIS = 5_000L

        val EMPTY = TrendSnapshot(LongArray(0), FloatArray(0))
    }
}

/**
 * 气压趋势：把气压读数按小段取平均，记住最近 [keepNanos]（默认 6 小时）。
 *
 * - 一开始每段很短（[firstBucketNanos]，默认 0.1 秒），上一层楼看得出形状。点数超过 [maxPoints] 时相邻两段并成一段、
 *   段长加倍，所以点数一直在一半到满之间，和曲线的像素宽度同级，合并时看不出变化。
 * - 只在页面打开、app 在前台时有读数，所以中间会有空白：两条读数间隔超过 [gapNanos] 时插一个 NaN，曲线断开，不把空白连成直线。
 * - 时间倒退（重开机？传感器换了基准）时清空重来。
 * - 当前还没满的那一段也算一个点（取到目前为止的平均），曲线的最右端总是最新的。
 *
 * 不是线程安全的：调用方加锁。纯计算，单元测试覆盖。
 */
class PressureTrend(
    private val firstBucketNanos: Long = DEFAULT_BUCKET_NANOS,
    private val maxPoints: Int = DEFAULT_MAX_POINTS,
    private val gapNanos: Long = DEFAULT_GAP_NANOS,
    private val keepNanos: Long = DEFAULT_KEEP_NANOS,
) {
    init {
        require(firstBucketNanos > 0) { "分段必须为正" }
        require(maxPoints >= 4) { "至少四个点" }
    }

    // 已经结束的各段（纳秒，hPa），前 count 个有效；一次最多多放两个（断线点和一段）
    private val times = LongArray(maxPoints + 2)
    private val values = FloatArray(maxPoints + 2)
    private var count = 0

    private var bucketNanos = firstBucketNanos
    private var bucketStart = 0L
    private var bucketSum = 0.0
    private var bucketCount = 0
    private var lastNanos = Long.MIN_VALUE

    /** 加一条读数（时间戳纳秒，气压 hPa）。非有限值、非正数忽略。返回是否收下。 */
    fun add(timestampNanos: Long, hpa: Float): Boolean {
        if (!hpa.isFinite() || hpa <= 0f) return false
        if (lastNanos != Long.MIN_VALUE && timestampNanos < lastNanos) clear()
        val gap = lastNanos != Long.MIN_VALUE && timestampNanos - lastNanos > gapNanos
        if (bucketCount > 0 && (gap || timestampNanos - bucketStart >= bucketNanos)) closeBucket()
        if (gap) push(lastNanos + (timestampNanos - lastNanos) / 2, Float.NaN)
        if (bucketCount == 0) bucketStart = timestampNanos
        bucketSum += hpa
        bucketCount++
        lastNanos = timestampNanos
        dropBefore(timestampNanos - keepNanos)
        if (count >= maxPoints) halve()
        return true
    }

    private fun closeBucket() {
        push(bucketStart + (lastNanos - bucketStart) / 2, (bucketSum / bucketCount).toFloat())
        bucketSum = 0.0
        bucketCount = 0
    }

    private fun push(nanos: Long, value: Float) {
        times[count] = nanos
        values[count] = value
        count++
    }

    /** 丢掉 [nanos] 之前的点；最前面留下的断线点没有意义，一起丢。 */
    private fun dropBefore(nanos: Long) {
        var drop = 0
        while (drop < count && (times[drop] < nanos || values[drop].isNaN())) drop++
        if (drop == 0) return
        times.copyInto(times, 0, drop, count)
        values.copyInto(values, 0, drop, count)
        count -= drop
    }

    /** 相邻两段并成一段，段长加倍；断线点原样留着，不跨过它合并。 */
    private fun halve() {
        var to = 0
        var from = 0
        while (from < count) {
            if (from + 1 < count && values[from].isFinite() && values[from + 1].isFinite()) {
                times[to] = times[from] + (times[from + 1] - times[from]) / 2
                values[to] = (values[from] + values[from + 1]) / 2
                from += 2
            } else {
                times[to] = times[from]
                values[to] = values[from]
                from++
            }
            to++
        }
        // 断线点多到合不动（几乎不会发生）：丢掉最早的一半，下次总有地方放
        if (to >= maxPoints) {
            val drop = to / 2
            times.copyInto(times, 0, drop, to)
            values.copyInto(values, 0, drop, to)
            to -= drop
        }
        count = to
        bucketNanos *= 2
    }

    fun clear() {
        count = 0
        bucketNanos = firstBucketNanos
        bucketSum = 0.0
        bucketCount = 0
        lastNanos = Long.MIN_VALUE
    }

    /** 当前的曲线：已经结束的各段，加上正在累积的这一段（放在最新读数的时间上）。 */
    fun snapshot(): TrendSnapshot {
        val extra = if (bucketCount > 0) 1 else 0
        val n = count + extra
        val t = LongArray(n) { if (it < count) times[it] / 1_000_000 else lastNanos / 1_000_000 }
        val v = FloatArray(n) { if (it < count) values[it] else (bucketSum / bucketCount).toFloat() }
        return TrendSnapshot(t, v)
    }

    companion object {
        const val DEFAULT_BUCKET_NANOS = 100_000_000L
        const val DEFAULT_MAX_POINTS = 1_200
        const val DEFAULT_GAP_NANOS = 20_000_000_000L
        const val DEFAULT_KEEP_NANOS = 6 * 3_600_000_000_000L

        /** 再短的间隔也没有新读数（气压计每 40 毫秒一条）；再长曲线的最右端就显得迟钝。 */
        private const val MIN_REFRESH_NANOS = 30_000_000L
        private const val MAX_REFRESH_NANOS = 1_000_000_000L

        /**
         * 记了 [spanMillis] 之后隔多久重画一次曲线：每次挪动不超过横轴的 1/600（一两个像素），看着是连续的；
         * 越往后挪得越慢，也就不用画得那么勤。
         */
        fun refreshNanos(spanMillis: Long): Long =
            (spanMillis * 1_000_000 / 600).coerceIn(MIN_REFRESH_NANOS, MAX_REFRESH_NANOS)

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
