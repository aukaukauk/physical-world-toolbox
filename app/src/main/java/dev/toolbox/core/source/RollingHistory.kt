package dev.toolbox.core.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest

/** 数据源页曲线的默认时间窗：最近 10 秒。 */
const val HISTORY_WINDOW_NANOS: Long = 10_000_000_000L

/** 快照最多多久发一次：约 30 帧每秒，曲线够顺，又不至于每条读数都复制一遍。 */
const val HISTORY_SNAPSHOT_INTERVAL_NANOS: Long = 33_000_000L

/**
 * 按时间窗的多轴滚动历史（数据源页「最近 10 秒」曲线的数据）。纯计算，不碰 Android API，单元测试覆盖。
 *
 * - 固定容量的环形缓冲，[add] 是 O(1)（摊还），不分配内存。
 * - 只保留最近 [windowNanos] 之内的点，**外加窗口左边最近的一个点**：「变化时」上报的传感器可能很久才来一条，
 *   曲线要从左边缘画起，就得知道进入窗口之前的值。
 * - 点数超过 [capacity] 时丢最旧的（采样率极高时窗口会短于 [windowNanos]）。默认 4096，SENSOR_DELAY_GAME
 *   下 10 秒约 500 个点，模拟器上 200 Hz 也只有 2000 个。
 * - 时间戳倒退（重新注册、时钟基准变化）时清空重来。
 * - 每个点存前 [axes] 个分量；读数分量不足的位置存 NaN，曲线在那里断开。
 *
 * 不是线程安全的：在一个协程里写、取快照（见 [historySnapshots]）。
 *
 * **放在哪一层**：缓冲由页面的 ViewModel 持有（通过 [historySnapshots]），不放在数据源里。
 * 数据源是全 app 共享、退后台就停的热流，只保留最后一条（replay = 1）；如果在数据源层存历史，
 * 每个被订阅过的传感器都要一直占着缓冲，而全传感器列表上可能有几十个。历史只在数据源页打开时有用，
 * 跟着 ViewModel 走，离开页面即释放；不同页面要的轴数、时间窗也可能不同。
 */
class RollingHistory(
    val axes: Int,
    val windowNanos: Long = HISTORY_WINDOW_NANOS,
    val capacity: Int = 4096,
) {
    init {
        require(axes >= 1) { "至少一个分量" }
        require(windowNanos > 0) { "时间窗必须为正" }
        require(capacity >= 2) { "容量至少 2" }
    }

    private val times = LongArray(capacity)
    private val data = FloatArray(capacity * axes)
    private var head = 0 // 最早一个点的位置
    private var count = 0

    /** 当前保存的点数（含窗口左边的那一个）。 */
    val size: Int get() = count

    /** 最新一个点的时间戳；没有点时为 null。 */
    val latestNanos: Long? get() = if (count == 0) null else times[slot(count - 1)]

    /** 加一个点。[values] 只取前 [axes] 个分量。 */
    fun add(timestampNanos: Long, values: FloatArray) {
        latestNanos?.let { if (timestampNanos < it) clear() }
        if (count == capacity) {
            head = (head + 1) % capacity
            count--
        }
        val s = slot(count)
        times[s] = timestampNanos
        for (a in 0 until axes) data[s * axes + a] = if (a < values.size) values[a] else Float.NaN
        count++
        prune(timestampNanos)
    }

    /**
     * 当前内容的不可变拷贝。
     *
     * @param endNanos 窗口右边缘，默认是最新一个点；界面按帧刷新时可以传当前时间
     *   （`SystemClock.elapsedRealtimeNanos()`，和传感器时间戳同一基准），让「变化时」的曲线也往左滚。
     */
    fun snapshot(endNanos: Long = latestNanos ?: 0L): HistorySnapshot {
        if (count == 0) return HistorySnapshot.empty(axes, windowNanos)
        val outTimes = LongArray(count)
        val outData = FloatArray(count * axes)
        for (i in 0 until count) {
            val s = slot(i)
            outTimes[i] = times[s]
            System.arraycopy(data, s * axes, outData, i * axes, axes)
        }
        return HistorySnapshot(axes, windowNanos, endNanos, outTimes, outData)
    }

    fun clear() {
        head = 0
        count = 0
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
}

/**
 * [RollingHistory] 的一次快照，不可变，可以直接交给界面在绘制阶段读。
 *
 * 第 i 个点的时间是 [timeAt]，第 a 个分量是 [valueAt]（可能是 NaN，表示这条读数没有这个分量）。
 * 第 0 个点可能在窗口左边（见 [RollingHistory]），[xFraction] 会小于 0，画的时候裁掉即可。
 */
class HistorySnapshot internal constructor(
    val axes: Int,
    val windowNanos: Long,
    /** 窗口右边缘。 */
    val endNanos: Long,
    private val times: LongArray,
    private val data: FloatArray,
) {
    val size: Int get() = times.size

    fun isEmpty(): Boolean = times.isEmpty()

    fun timeAt(i: Int): Long = times[i]

    fun valueAt(i: Int, axis: Int): Float = data[i * axes + axis]

    /** 前三个分量的合成值（「粗线是合成值」）；任一分量不是有限值时为 NaN。 */
    fun magnitudeAt(i: Int): Float {
        var sum = 0.0
        for (a in 0 until minOf(3, axes)) {
            val v = valueAt(i, a)
            if (!v.isFinite()) return Float.NaN
            sum += v.toDouble() * v
        }
        return kotlin.math.sqrt(sum).toFloat()
    }

    /**
     * 第 i 个点在横轴上的位置：0 是窗口左边缘，1 是右边缘。
     * @param endNanos 右边缘对应的时间，默认是快照时的 [HistorySnapshot.endNanos]。
     */
    fun xFraction(i: Int, endNanos: Long = this.endNanos): Float =
        1f - (endNanos - times[i]).toFloat() / windowNanos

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

/**
 * ViewModel 里的标准写法：把一个传感器的读数流变成滚动历史的快照流。
 * 每个收集者有自己的缓冲。先发一个空快照；之后快照最多每 [minIntervalNanos] 发一次，
 * 间隔内来的读数不会丢：最后一条会在间隔到了以后补发（「变化时」的传感器停下来时，曲线停在最新值上）。
 *
 * ```
 * val history: StateFlow<HistorySnapshot> = source.readings
 *     .historySnapshots(axes = 3)
 *     .flowOn(Dispatchers.Default)
 *     .stateInScreen(viewModelScope, HistorySnapshot.empty(3))
 * ```
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<SensorReading>.historySnapshots(
    axes: Int,
    windowNanos: Long = HISTORY_WINDOW_NANOS,
    minIntervalNanos: Long = HISTORY_SNAPSHOT_INTERVAL_NANOS,
    capacity: Int = 4096,
): Flow<HistorySnapshot> {
    val upstream = this
    return flow {
        // 每个收集者一份缓冲
        val history = RollingHistory(axes, windowNanos, capacity)
        var lastEmit = Long.MIN_VALUE
        emit(HistorySnapshot.empty(axes, windowNanos))
        // transformLatest：新读数到来时先取消并等上一块结束，再开始新的一块，所以对 history 的访问是顺序的。
        // 每条读数都先写进缓冲（不挂起，不会被取消掉），再决定立即发还是等到间隔满了再发。
        emitAll(
            upstream.transformLatest { reading ->
                val t = reading.timestampNanos
                history.add(t, reading.values)
                val since = t - lastEmit
                if (lastEmit != Long.MIN_VALUE && since in 0 until minIntervalNanos) {
                    delay((minIntervalNanos - since) / 1_000_000L + 1)
                }
                lastEmit = t
                emit(history.snapshot())
            },
        )
    }
}
