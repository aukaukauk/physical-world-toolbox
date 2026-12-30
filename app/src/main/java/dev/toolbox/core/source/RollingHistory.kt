package dev.toolbox.core.source

/** 数据源页曲线的默认时间窗：最近 10 秒。 */
const val HISTORY_WINDOW_NANOS: Long = 10_000_000_000L

/**
 * 时间窗分成多少格。一格里来了三条以上读数时，只留这一格里每个分量的最低值和最高值两个点。
 *
 * 10 秒窗口一格 10 ms：按 60 Hz 注册的传感器（[SENSOR_PERIOD_MICROS]）每格最多一条，10 秒约 600 个点原样保留；
 * 硬件给得比请求的快（档位取整到 100 Hz、200 Hz 之类）也还是每格两条，不丢。只有更快时才合成包络，曲线本来就是每个像素列
 * 只画最高、最低（`TimeSeriesChart`），一格约一个像素，看不出差别。点数有上限，10 秒窗口一定装得下，
 * 每帧复制一份快照的开销也有上限。
 */
const val HISTORY_BUCKETS: Int = 1_000

/** 默认容量：每格最多两个点（10 秒最多约 2000 个，60 Hz 时约 600 个），加上窗口左边的那一个点和跨格的余量。 */
const val HISTORY_CAPACITY: Int = 2 * HISTORY_BUCKETS + 8

/**
 * 按时间窗的多轴滚动历史（数据源页「最近 10 秒」曲线的数据）。纯计算，不碰 Android API，单元测试覆盖。
 *
 * - 固定容量的环形缓冲，[add] 是 O(分量数)，不分配内存。
 * - 只保留最近 [windowNanos] 之内的点，**外加窗口左边最近的一个点**：「变化时」上报的传感器可能很久才来一条，
 *   曲线要从左边缘画起，就得知道进入窗口之前的值。
 * - 按 [bucketNanos] 分格抽稀（默认时间窗的 1/[HISTORY_BUCKETS]）：同一格里最多两个点，第三条起把两点合成
 *   「各分量的最低值、最高值」，第二个点的时间跟到最新一条。采样率再高，窗口里的点数也不超过两倍格数，
 *   10 秒就一定装得下。[bucketNanos] 为 0 时不抽稀，每条都存。
 * - 点数超过 [capacity] 时丢最旧的（只有不抽稀、采样率又极高时窗口才会因此变短）。
 * - 时间戳倒退（重新注册、时钟基准变化）时清空重来。
 * - 每个点存前 [axes] 个分量；读数分量不足的位置存 NaN，曲线在那里断开。另存一份前三个分量的合成值
 *   （[HistorySnapshot.magnitudeAt]），在原始读数上算，抽稀时和分量一样取最低、最高，所以合成值的包络是准的。
 *
 * 不是线程安全的：写和取快照在两个协程里时用 [SpanHistory]，它加了锁。
 *
 * **放在哪一层**：缓冲由页面的 ViewModel 持有（通过 [SpanHistory]），不放在数据源里。
 * 数据源是全 app 共享、退后台就停的热流，只保留最后一条（replay = 1）；如果在数据源层存历史，
 * 每个被订阅过的传感器都要一直占着缓冲，而「数据源」页签上可能有几十个。历史只在数据源页打开时有用，
 * 跟着 ViewModel 走，离开页面即释放；不同页面要的轴数、时间窗也可能不同。
 */
class RollingHistory(
    val axes: Int,
    val windowNanos: Long = HISTORY_WINDOW_NANOS,
    val capacity: Int = HISTORY_CAPACITY,
    val bucketNanos: Long = windowNanos / HISTORY_BUCKETS,
) {
    init {
        require(axes >= 1) { "至少一个分量" }
        require(windowNanos > 0) { "时间窗必须为正" }
        require(capacity >= 2) { "容量至少 2" }
        require(bucketNanos >= 0) { "分格不能为负" }
    }

    /** 每个点存的值：[axes] 个分量，再加一个合成值。 */
    private val stride = axes + 1
    private val times = LongArray(capacity)
    private val data = FloatArray(capacity * stride)
    private var head = 0 // 最早一个点的位置
    private var count = 0

    /** 上一次断开（[breakLine]）以后加了几个点。断开前后的点不合进同一格。 */
    private var sinceBreak = 0

    /** 当前保存的点数（含窗口左边的那一个）。 */
    val size: Int get() = count

    /** 最新一个点的时间戳；没有点时为 null。 */
    val latestNanos: Long? get() = if (count == 0) null else times[slot(count - 1)]

    /** 加一个点。[values] 只取前 [axes] 个分量。 */
    fun add(timestampNanos: Long, values: FloatArray) {
        latestNanos?.let { if (timestampNanos < it) clear() }
        if (mergeIntoBucket(timestampNanos, values)) {
            prune(timestampNanos)
            return
        }
        append(timestampNanos, values)
        prune(timestampNanos)
    }

    /**
     * 在最新一个点后面断开：后面再来的点不和前面的连成一条线（页面退到后台又回来、信号断了又连上，中间没有读数）。
     * 还没有点、刚断开过时什么也不做。
     */
    fun breakLine() {
        val t = latestNanos ?: return
        if (sinceBreak == 0) return
        append(t, NO_VALUES)
        sinceBreak = 0
    }

    private fun append(timestampNanos: Long, values: FloatArray) {
        if (count == capacity) {
            head = (head + 1) % capacity
            count--
        }
        val base = slot(count) * stride
        times[slot(count)] = timestampNanos
        for (a in 0 until axes) data[base + a] = if (a < values.size) values[a] else Float.NaN
        data[base + axes] = magnitudeOf(values)
        count++
        sinceBreak++
    }

    /**
     * 最后两个点和这条读数在同一格时，把它们合成「最低、最高」两个点。返回是否合并了。
     * 第一个点的时间不动（这一格的开始），第二个点的时间跟到最新这条。
     */
    private fun mergeIntoBucket(t: Long, values: FloatArray): Boolean {
        if (bucketNanos <= 0 || count < 2 || sinceBreak < 2) return false
        val lastSlot = slot(count - 1)
        val prevSlot = slot(count - 2)
        val bucket = Math.floorDiv(t, bucketNanos)
        if (Math.floorDiv(times[lastSlot], bucketNanos) != bucket) return false
        if (Math.floorDiv(times[prevSlot], bucketNanos) != bucket) return false
        val lo = prevSlot * stride
        val hi = lastSlot * stride
        for (a in 0..axes) {
            val v = when {
                a == axes -> magnitudeOf(values)
                a < values.size -> values[a]
                else -> Float.NaN
            }
            val p = data[lo + a]
            val q = data[hi + a]
            data[lo + a] = finiteMin(finiteMin(p, q), v)
            data[hi + a] = finiteMax(finiteMax(p, q), v)
        }
        times[lastSlot] = t
        return true
    }

    /** 当前内容的不可变拷贝，窗口右边缘是最新一个点。 */
    fun snapshot(): HistorySnapshot {
        val latest = latestNanos ?: return HistorySnapshot.empty(axes, windowNanos)
        val outTimes = LongArray(count) { times[slot(it)] }
        val outData = FloatArray(count * stride)
        for (i in 0 until count) System.arraycopy(data, slot(i) * stride, outData, i * stride, stride)
        return HistorySnapshot(axes, windowNanos, latest, outTimes, outData)
    }

    fun clear() {
        head = 0
        count = 0
        sinceBreak = 0
    }

    private fun slot(i: Int) = (head + i) % capacity

    /** 第二早的点也在窗口外时，最早的点就用不到了。 */
    private fun prune(nowNanos: Long) {
        val start = nowNanos - windowNanos
        while (count >= 2 && times[slot(1)] <= start) {
            head = (head + 1) % capacity
            count--
        }
    }

    /** 前三个分量（不足三个就用全部）的合成值；任一分量不是有限值时为 NaN。 */
    private fun magnitudeOf(values: FloatArray): Float {
        var sum = 0.0
        for (a in 0 until minOf(3, axes)) {
            val v = if (a < values.size) values[a] else return Float.NaN
            if (!v.isFinite()) return Float.NaN
            sum += v.toDouble() * v
        }
        return kotlin.math.sqrt(sum).toFloat()
    }
}

/** 断开处的点：一个分量也没有，存进去全是 NaN。 */
private val NO_VALUES = FloatArray(0)

/** NaN 不参与比较：两个都是 NaN 才是 NaN。 */
private fun finiteMin(a: Float, b: Float): Float = when {
    a.isNaN() -> b
    b.isNaN() -> a
    else -> minOf(a, b)
}

private fun finiteMax(a: Float, b: Float): Float = when {
    a.isNaN() -> b
    b.isNaN() -> a
    else -> maxOf(a, b)
}

/**
 * [RollingHistory] 的一次快照，不可变，可以直接交给界面在绘制阶段读。
 *
 * 第 i 个点的时间是 [timeAt]，第 a 个分量是 [valueAt]（可能是 NaN，表示这条读数没有这个分量）。
 * 第 0 个点可能在窗口左边（见 [RollingHistory]），画的时候裁掉即可。
 */
class HistorySnapshot internal constructor(
    val axes: Int,
    val windowNanos: Long,
    /** 窗口右边缘。 */
    val endNanos: Long,
    private val times: LongArray,
    /** 每个点 [axes] 个分量加一个合成值。 */
    private val data: FloatArray,
) {
    private val stride = axes + 1

    val size: Int get() = times.size

    fun isEmpty(): Boolean = times.isEmpty()

    fun timeAt(i: Int): Long = times[i]

    fun valueAt(i: Int, axis: Int): Float = data[i * stride + axis]

    /**
     * 前三个分量的合成值（「粗线是合成值」）；任一分量不是有限值时为 NaN。
     * 在每条原始读数上算好再抽稀（见 [RollingHistory]），不是用抽稀后的分量现算的。
     */
    fun magnitudeAt(i: Int): Float = data[i * stride + axes]

    /**
     * 窗口内（含左边那一个点）某个分量的有限值范围，给纵轴定刻度；没有有限值时为 null。
     * [axis] 为 null 时取全部分量的范围。
     */
    fun range(axis: Int? = null): ClosedFloatingPointRange<Float>? {
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        val axisRange = if (axis == null) 0 until axes else axis..axis
        for (i in times.indices) {
            for (a in axisRange) {
                val v = valueAt(i, a)
                if (v.isFinite()) {
                    if (v < lo) lo = v
                    if (v > hi) hi = v
                }
            }
        }
        return if (lo <= hi) lo..hi else null
    }

    companion object {
        fun empty(axes: Int, windowNanos: Long = HISTORY_WINDOW_NANOS) =
            HistorySnapshot(axes, windowNanos, 0L, LongArray(0), FloatArray(0))
    }
}
