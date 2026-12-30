package dev.toolbox.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 给曲线用的环形缓冲：最多 [capacity] 个采样，每个采样有一个时间戳和 [lineCount] 个值（多轴传感器一轴一条线）。
 * 满了以后新的覆盖最旧的，不分配新内存。
 *
 * 用法：页面里 `val buffer = remember { TimeSeriesBuffer(capacity = 600, lineCount = 4) }`，
 * 在 `LaunchedEffect` 里收集读数并 `buffer.add(…)`；把 buffer 交给 [TimeSeriesChart] / [Sparkline]。
 * 图表在 **绘制阶段** 读 [version]，所以每来一条数据只重绘图表，不重组页面。
 *
 * - 只在主线程写（`LaunchedEffect` 里收集 Flow 就是主线程）。
 * - 非有限值（NaN、无穷大）照样存，图表画到这里断开。
 * - 容量按「窗口时长 × 最高采样率」估：10 秒 × 50 Hz 用 600 足够；更高的采样率先抽稀再写入
 *   （数据源页的滚动历史每 10 ms 最多留两个点，10 秒最多约 2000 个），缓冲要装得下整个窗口。
 *   图表本身每个像素列只画最高和最低两个点。
 */
@Stable
class TimeSeriesBuffer(
    val capacity: Int,
    val lineCount: Int = 1,
) {
    init {
        require(capacity > 0) { "capacity 必须大于 0" }
        require(lineCount in 1..MAX_LINES) { "lineCount 只支持 1 到 $MAX_LINES 条" }
    }

    private val times = LongArray(capacity)
    private val values = Array(lineCount) { FloatArray(capacity) }
    private var start = 0

    // 有连续序号的不可变快照来自同一条历史时，按序号（而非时间）对齐。换线、清空和手写数据都会中断。
    private var stream: Any? = null
    private var streamStart = 0L
    private var sources: IntArray? = null

    /** 上一个版本去掉 [discarded] 个点后，有多少个点原样保留在这个版本的开头。 */
    internal var retained = 0
        private set
    internal var discarded = 0
        private set

    /**
     * 每条已稳定的采样由「连续段、段内序号」唯一标识。错过数帧或交替用两支笔画也能准确找回。
     * 如果不能证明窗口靠前的点完全相同，整段作废。末两个点一直按未定稿处理。
     */
    internal var segment = 0L
        private set
    internal var firstNumber = 0L
        private set

    private fun advance() {
        if (retained == 0) {
            segment++
            firstNumber = 0L
        } else firstNumber += discarded
    }

    /** 当前存了多少个采样。 */
    var size: Int = 0
        private set

    private var versionState by mutableIntStateOf(0)

    /** 是否为空。是状态：从空变成有数据（或清空）时，读它的地方会重组，用来切换空状态的提示。 */
    var isEmpty: Boolean by mutableStateOf(true)
        private set

    /** 每次写入都会变。**在绘制阶段读**（Canvas / drawBehind 的 lambda 里），只触发重绘。 */
    val version: Int get() = versionState

    /** 写入一个单值采样。 */
    fun add(timeMillis: Long, value: Float) {
        val i = slot()
        times[i] = timeMillis
        values[0][i] = value
        for (l in 1 until lineCount) values[l][i] = Float.NaN
        commit()
    }

    /** 写入一个三值采样（三轴传感器）。多出来的线填 NaN，少的值丢掉。 */
    fun add(timeMillis: Long, v0: Float, v1: Float, v2: Float) {
        val i = slot()
        times[i] = timeMillis
        values[0][i] = v0
        if (lineCount > 1) values[1][i] = v1
        if (lineCount > 2) values[2][i] = v2
        for (l in 3 until lineCount) values[l][i] = Float.NaN
        commit()
    }

    /** 写入一个三轴加合成值的采样（四条线：X、Y、Z、合成值）。 */
    fun add(timeMillis: Long, v0: Float, v1: Float, v2: Float, v3: Float) {
        val i = slot()
        times[i] = timeMillis
        values[0][i] = v0
        if (lineCount > 1) values[1][i] = v1
        if (lineCount > 2) values[2][i] = v2
        if (lineCount > 3) values[3][i] = v3
        for (l in 4 until lineCount) values[l][i] = Float.NaN
        commit()
    }

    /** 写入任意条数的采样，[sample] 的长度不够时其余线填 NaN。 */
    fun add(timeMillis: Long, sample: FloatArray) {
        val i = slot()
        times[i] = timeMillis
        for (l in 0 until lineCount) values[l][i] = if (l < sample.size) sample[l] else Float.NaN
        commit()
    }

    /**
     * 整段替换：丢掉现有采样，换成 [count] 个新采样（0 最旧），只触发一次重画。数据源那边每帧给一整份快照时用
     * （见 `ui/HistoryCharts.kt` 的 `setFrom(HistorySnapshot, …)`）。超过 [capacity] 时只留最新的。
     *
     * 内联：每帧要填上千个点、每点几条线，lambda 不内联的话每个值都要装箱一次。
     *
     * @param time 第 i 个采样的时间（毫秒）。
     * @param value 第 line 条线第 i 个采样的值，没有就给 NaN。
     */
    inline fun replaceAll(count: Int, time: (index: Int) -> Long, value: (line: Int, index: Int) -> Float) {
        val skip = (count - capacity).coerceAtLeast(0)
        val n = count - skip
        if (n == 0) {
            clear()
            return
        }
        val head = time(skip)
        val drop = findStart(head, n)
        var shared = if (drop < 0) 0 else size - drop - 2
        // 重叠的旧数据还在原来下标或其右边，可边比较边往左写，无须镜像数组。
        for (k in 0 until n) {
            val t = if (k == 0) head else time(skip + k)
            if (k < shared && timeAt(k + drop) != t) shared = 0
            writeTime(k, t)
            for (l in 0 until lineCount) {
                val v = value(l, skip + k)
                if (k < shared && valueAt(l, k + drop).toRawBits() != v.toRawBits()) shared = 0
                writeValue(l, k, v)
            }
        }
        finishReplace(n, shared, drop)
    }

    /** 找不到首点、旧环已绕回或新窗提前结束时从头画。重叠部分每一点还要逐一比对。 */
    @PublishedApi
    internal fun findStart(timeMillis: Long, count: Int): Int {
        if (size <= 2 || start != 0) return -1
        var i = 0
        while (i < size - 2 && times[i] < timeMillis) i++
        return if (i < size - 2 && times[i] == timeMillis && count >= size - i) i else -1
    }

    /** 同一来源的末两个点可能还在合成包络。只复用这两点以前的交集，并把所有新点、改过的点一次写完。 */
    internal inline fun replaceWindow(
        owner: Any,
        firstSample: Long,
        count: Int,
        columns: IntArray,
        time: (Int) -> Long,
        value: (Int, Int) -> Float,
    ) {
        val n = minOf(count, capacity)
        val skip = count - n
        val first = firstSample + skip
        val drop = first - streamStart
        val follows = stream === owner && columns.contentEquals(sources) && drop in 0L..size.toLong() &&
            first + n >= streamStart + size
        discarded = if (follows) drop.toInt() else 0
        retained = if (follows) (size - discarded - 2).coerceAtLeast(0) else 0
        advance()
        start = if (retained == 0) 0 else (start + discarded) % capacity
        for (i in retained until n) {
            val at = (start + i) % capacity
            times[at] = time(skip + i)
            for (line in 0 until lineCount) values[line][at] = value(line, skip + i)
        }
        stream = owner
        sources = columns
        streamStart = first
        size = n
        if (isEmpty != (n == 0)) isEmpty = n == 0
        versionState++
    }

    @PublishedApi
    internal fun writeTime(index: Int, timeMillis: Long) {
        times[index] = timeMillis
    }

    @PublishedApi
    internal fun writeValue(line: Int, index: Int, value: Float) {
        values[line][index] = value
    }

    @PublishedApi
    internal fun finishReplace(count: Int, shared: Int, drop: Int) {
        stream = null
        retained = shared
        discarded = if (shared > 0) drop else 0
        advance()
        start = 0
        size = count
        isEmpty = count == 0
        versionState++
    }

    /** 清空（例如切换了数据源）。 */
    fun clear() = finishReplace(0, 0, 0)

    /** 第 [index] 个采样的时间，0 是最旧的。 */
    fun timeAt(index: Int): Long = times[physical(index)]

    /** 第 [line] 条线的第 [index] 个值，0 是最旧的。 */
    fun valueAt(line: Int, index: Int): Float = values[line][physical(index)]

    /** 最新一个采样的时间；空时为 null。 */
    val latestTime: Long? get() = if (size == 0) null else timeAt(size - 1)

    private fun physical(index: Int): Int {
        if (index !in 0 until size) throw IndexOutOfBoundsException("index $index, size $size")
        val pos = start + index
        return if (pos >= capacity) pos - capacity else pos
    }

    private fun slot(): Int {
        stream = null
        discarded = if (size == capacity) 1 else 0
        retained = size - discarded
        advance()
        return if (size < capacity) {
            (start + size).also { size++ } % capacity
        } else {
            start.also { start = (start + 1) % capacity }
        }
    }

    private fun commit() {
        if (isEmpty) isEmpty = false
        versionState++
    }

    companion object {
        /** 离线图表已经按列排好。新缓冲里没有旧点要对齐，整列复制一次即可。 */
        internal fun fromColumns(times: LongArray, values: Array<FloatArray>, size: Int): TimeSeriesBuffer {
            val buffer = TimeSeriesBuffer(size.coerceAtLeast(1), values.size)
            times.copyInto(buffer.times, endIndex = size)
            for (line in values.indices) values[line].copyInto(buffer.values[line], endIndex = size)
            buffer.finishReplace(size, 0, 0)
            return buffer
        }

        /**
         * 最多几条线。常见的是三轴加合成值（4 条）；按分量挑线时（`setFrom(snapshot, axes)`）
         * 厂商私有传感器的数组一般是 16 个分量，也有几十个的，所以留到 64。
         */
        const val MAX_LINES = 64

        /**
         * 从现成的列表建一个缓冲，每条线一个 `List<Float>`，采样在 [spanMillis] 里均匀分布、最新一个在时间 [spanMillis]。
         * 预览、组件展示页、或者数据本来就是一整段的情况用。
         */
        fun of(spanMillis: Long, vararg lines: List<Float>): TimeSeriesBuffer {
            require(lines.isNotEmpty()) { "至少要一条线" }
            val n = lines.maxOf { it.size }
            val buffer = TimeSeriesBuffer(capacity = n.coerceAtLeast(1), lineCount = lines.size)
            for (i in 0 until n) {
                val t = if (n == 1) spanMillis else spanMillis * i / (n - 1)
                buffer.add(t, FloatArray(lines.size) { l -> lines[l].getOrElse(i) { Float.NaN } })
            }
            return buffer
        }
    }
}

/** 纵轴范围。 */
@Immutable
sealed interface ChartRange {
    /** 固定范围，例如加速度计 −4 到 12 m/s²。超出的点贴着上下边画。 */
    data class Fixed(val min: Float, val max: Float) : ChartRange

    /**
     * 按窗口里的数据自适应，上下各留 [padding]（占范围的比例）。
     * @param minSpan 范围至少这么大，避免读数几乎不变时把噪声放大成满屏的锯齿（例如气压计给 0.5 hPa）。
     * @param includeZero 范围总是包含 0。
     */
    data class Auto(val minSpan: Float = 0f, val includeZero: Boolean = false, val padding: Float = 0.1f) : ChartRange

    /** 平时就是 [min] 到 [max]；数据超出哪一边，哪一边就往外放，留出 [padding]（占范围的比例）。 */
    data class AtLeast(val min: Float, val max: Float, val padding: Float = 0.05f) : ChartRange
}

/**
 * 根据数据的最小 / 最大值算出要画的纵轴范围。数据为空（[dataMin] 不是有限值）时返回 null。
 * [references] 是参考线，自适应时也会被包进范围里。
 */
internal fun resolveRange(range: ChartRange, dataMin: Float, dataMax: Float, references: List<Float> = emptyList()): Pair<Float, Float>? {
    when (range) {
        is ChartRange.Fixed -> return if (range.max > range.min) range.min to range.max else null
        is ChartRange.AtLeast -> {
            val lo = if (dataMin.isFinite() && dataMin < range.min) dataMin else range.min
            val hi = if (dataMax.isFinite() && dataMax > range.max) dataMax else range.max
            if (hi <= lo) return null
            val pad = (hi - lo) * range.padding
            return (if (lo < range.min) lo - pad else lo) to (if (hi > range.max) hi + pad else hi)
        }
        is ChartRange.Auto -> {
            var lo = dataMin
            var hi = dataMax
            references.forEach { r ->
                if (r.isFinite()) {
                    lo = if (lo.isFinite()) minOf(lo, r) else r
                    hi = if (hi.isFinite()) maxOf(hi, r) else r
                }
            }
            if (!lo.isFinite() || !hi.isFinite()) return null
            if (range.includeZero) {
                lo = minOf(lo, 0f)
                hi = maxOf(hi, 0f)
            }
            var span = hi - lo
            val minSpan = maxOf(range.minSpan, 1e-6f)
            if (span < minSpan) {
                // 厂商原始通道没有规定量程。数值较大时加减 5e-7 仍是自身，会让像素映射除以零。
                val mid = if (hi == lo) lo else (hi + lo) / 2f
                lo = mid - minSpan / 2f
                hi = mid + minSpan / 2f
                span = minSpan
                if (lo == mid || hi == mid) {
                    val step = Math.ulp(mid)
                    lo = (mid - step).coerceAtLeast(-Float.MAX_VALUE)
                    hi = (mid + step).coerceAtMost(Float.MAX_VALUE)
                    span = hi - lo
                }
            }
            val pad = span * range.padding
            return (lo - pad).coerceAtLeast(-Float.MAX_VALUE) to (hi + pad).coerceAtMost(Float.MAX_VALUE)
        }
    }
}

/**
 * 自适应纵轴（[ChartRange.Auto]、[ChartRange.AtLeast]）这一帧画出来的范围 [lo]..[hi]，由 [settleAutoRange] 逐帧推进。
 * [needLo]..[needHi] 是这一帧数据需要的范围（[resolveRange] 的结果），[timeMillis] 是这一帧最新采样的时间。
 */
@Immutable
internal data class AxisWindow(
    val lo: Float,
    val hi: Float,
    val needLo: Float,
    val needHi: Float,
    val timeMillis: Long,
    val shrinking: Boolean,
)

/** [settleAutoRange] 的参数。 */
internal object AutoRangeSettle {
    /** 画出来的范围里有这么大比例是空着的（数据用不到），才开始往回收。小于它就不动，噪声进出窗口时纵轴不抖。 */
    const val LOOSE_FRACTION = 0.25f

    /** 往回收的快慢：按数据的时间指数逼近，时间常数（毫秒）。约 1.2 秒走完九成五，两三秒完全落到位。 */
    const val SHRINK_TIME_CONSTANT_MILLIS = 400.0

    /** 空着的部分不到画出范围的这么大比例时，直接落到需要的范围，结束这次收缩。 */
    const val LANDED_FRACTION = 0.01f
}

/**
 * 自适应纵轴的下一帧范围（纯函数）。曲线每画一帧调一次，[previous] 是上一帧的结果。
 *
 * - 需要的范围（[needLo]..[needHi]）超出了画出来的范围：超出的那一边**立即**放大，曲线从不画到纵轴外面。
 * - 需要的范围比画出来的小得不多（空着的不到 [AutoRangeSettle.LOOSE_FRACTION]）：不动。
 * - 小得多了：两边按数据时间慢慢收向需要的范围（[AutoRangeSettle.SHRINK_TIME_CONSTANT_MILLIS]），
 *   收的过程中范围始终包住需要的范围，最后正好落在它上面。[smooth] 为 false（减少动态效果）时直接落到位。
 * - 时间倒退（数据清空后重来），或者时间没动、需要的范围却变了（整段数据换掉了，例如记录详情换了一列）：直接用需要的范围。
 *
 * 纵轴标签和曲线都按返回的 [AxisWindow.lo]..[AxisWindow.hi] 画，所以标出来的数和曲线始终对得上。
 */
internal fun settleAutoRange(
    previous: AxisWindow?,
    needLo: Float,
    needHi: Float,
    timeMillis: Long,
    smooth: Boolean,
): AxisWindow {
    fun exact() = AxisWindow(needLo, needHi, needLo, needHi, timeMillis, shrinking = false)
    if (previous == null || timeMillis < previous.timeMillis) return exact()
    val dt = timeMillis - previous.timeMillis
    if (dt == 0L) {
        return if (needLo == previous.needLo && needHi == previous.needHi) previous else exact()
    }
    val lo = minOf(previous.lo, needLo)
    val hi = maxOf(previous.hi, needHi)
    val need = needHi - needLo
    val shrinking = previous.shrinking || need < (hi - lo) * (1f - AutoRangeSettle.LOOSE_FRACTION)
    if (!shrinking) return AxisWindow(lo, hi, needLo, needHi, timeMillis, shrinking = false)
    if (!smooth) return exact()
    val k = (1.0 - kotlin.math.exp(-dt / AutoRangeSettle.SHRINK_TIME_CONSTANT_MILLIS)).toFloat()
    // lo ≤ needLo、hi ≥ needHi，往需要的范围插值不会越过它
    val nextLo = minOf(lo + (needLo - lo) * k, needLo)
    val nextHi = maxOf(hi + (needHi - hi) * k, needHi)
    val slack = (needLo - nextLo) + (nextHi - needHi)
    if (slack <= (nextHi - nextLo) * AutoRangeSettle.LANDED_FRACTION) return exact()
    return AxisWindow(nextLo, nextHi, needLo, needHi, timeMillis, shrinking = true)
}

/**
 * 迷你曲线的纵坐标：把值映射到 [top, bottom]（像素，向下为正），最大值在 top。
 * 全部相等时画在正中间，和原型的 `hi === lo ? 12` 一致。非有限值返回 NaN。
 */
internal fun sparkY(value: Float, lo: Float, hi: Float, top: Float, bottom: Float): Float {
    if (!value.isFinite()) return Float.NaN
    if (!(hi > lo)) return (top + bottom) / 2f
    return bottom - (value - lo) / (hi - lo) * (bottom - top)
}
