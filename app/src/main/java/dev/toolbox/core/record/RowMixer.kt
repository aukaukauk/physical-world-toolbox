package dev.toolbox.core.record

/** 一个数据源的一条读数：各列的值，没有的是 NaN。 */
class SourceRow(val timestampNanos: Long, val values: DoubleArray)

/** 两行之间收到的读数怎么合成一行里的那几格。 */
interface RowWindow {
    fun add(values: DoubleArray)

    /** 填进 [out] 的 [offset] 起的几格，并开始下一段。这一段没有读数时留着 NaN。 */
    fun take(out: DoubleArray, offset: Int)
}

/**
 * 取最近的一条。
 *
 * @param keeps 「变了才报」的数据源（光线、蜂窝）：没有新读数就是没变，下一行照写现在这个值。
 */
class LatestWindow(private val keeps: Boolean = false) : RowWindow {
    private var latest: DoubleArray? = null

    override fun add(values: DoubleArray) {
        latest = values
    }

    override fun take(out: DoubleArray, offset: Int) {
        latest?.copyInto(out, offset)
        if (!keeps) latest = null
    }
}

/**
 * 几个数据源的读数并成一张表的行。每行一个时刻，各数据源占自己的几列，这一刻没有读数的格子是 NaN。纯计算，单元测试覆盖。
 *
 * - 全部都记（[add]）：相隔不到 [MIN_GAP_NANOS] 的读数并在同一行，时刻是其中第一条的，所以每秒最多 100 行。
 * - 隔一段记一次（[collect] 收着，[tick] 写一行）：这段时间里的读数由各自的 [RowWindow] 合成。
 *
 * 只能在一条协程里用。
 *
 * @param widths 各数据源占几列。
 * @param write 写一行；数组会重复用，收的人要自己复制。
 */
class RowMixer(
    private val widths: List<Int>,
    private val windows: List<RowWindow>,
    private val write: (timestampNanos: Long, values: DoubleArray) -> Unit,
) {
    private val offsets = widths.runningFold(0, Int::plus)
    private val row = DoubleArray(widths.sum()) { Double.NaN }
    private var rowStart: Long? = null
    private var last = Long.MIN_VALUE

    fun add(source: Int, timestampNanos: Long, values: DoubleArray) {
        // 几个数据源的读数到得有先有后，时间不能倒着走
        val t = maxOf(timestampNanos, last)
        val start = rowStart
        if (start != null && t - start >= MIN_GAP_NANOS) flush()
        if (rowStart == null) rowStart = t
        last = maxOf(last, rowStart!!)
        values.copyInto(row, offsets[source], 0, minOf(values.size, widths[source]))
    }

    /** 把还没写的那一行写掉。停止录制时调。 */
    fun flush() {
        val start = rowStart ?: return
        rowStart = null
        write(start, row)
        row.fill(Double.NaN)
    }

    fun collect(source: Int, values: DoubleArray) = windows[source].add(values)

    /** 到点了：写一行。一个读数都没有时不写。 */
    fun tick(timestampNanos: Long) {
        windows.forEachIndexed { i, window -> window.take(row, offsets[i]) }
        if (row.any { !it.isNaN() }) write(timestampNanos, row)
        row.fill(Double.NaN)
    }

    companion object {
        const val MIN_GAP_NANOS = 10_000_000L
    }
}
