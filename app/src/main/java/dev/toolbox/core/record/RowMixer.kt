package dev.toolbox.core.record

/** 一个数据源的一条读数：各列的值，没有的是 NaN。 */
class SourceRow(val timestampNanos: Long, val values: DoubleArray)

/** 两行之间收到的读数怎么合成一行里的那几格。 */
interface RowWindow {
    fun add(values: DoubleArray)

    /** 填进 [out] 的 [offset] 起的几格，并开始下一段。这一段没有读数时留着 NaN。 */
    fun take(out: DoubleArray, offset: Int)

    /** 数据源断了：以前的值不能再照写。断之前这一段里已经收到的照样算。 */
    fun lost() = Unit
}

/**
 * 取最近的一条。
 *
 * @param keeps 「变了才报」的数据源（光线、蜂窝）：没有新读数就是没变，下一行照写现在这个值；断了就不知道变没变，空着。
 */
class LatestWindow(private val keeps: Boolean = false) : RowWindow {
    /** 这一段里新来的。 */
    private var fresh: DoubleArray? = null

    /** 没有新来的时候照写的。 */
    private var known: DoubleArray? = null

    override fun add(values: DoubleArray) {
        fresh = values
        if (keeps) known = values
    }

    override fun take(out: DoubleArray, offset: Int) {
        (fresh ?: known)?.copyInto(out, offset)
        fresh = null
    }

    override fun lost() {
        known = null
    }
}

/**
 * 几个数据源的读数并成一张表的行。每行一个时刻，各数据源占自己的几列，这一刻没有读数的格子是 NaN。纯计算，单元测试覆盖。
 *
 * - 全部都记（[add]）：相隔不到 [MIN_GAP_NANOS] 的读数并在同一行，时刻是其中第一条的，所以每秒最多 100 行。
 *   几个数据源的读数到得有先有后，先攒 [SETTLE_NANOS]，按时刻排好再拼。
 *   一行里每个数据源只有一条。挨得太近的往后挪一点，占下一行：每秒不到 100 条的，偶尔两条一起到也一条不少。
 *   一直比这还快的（别的页面把传感器开快了）挪不下，留后来的那条。
 * - 隔一段记一次（[collect] 收着，[tick] 写一行）：这段时间里的读数由各自的 [RowWindow] 合成。
 *
 * 全部都记时，一阵没有新读数了调 [settle]。停的时候都要调 [finish]。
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
    /** 一条读数。[at] 是它排在哪一刻：它自己的时刻，或者往后挪了一点。 */
    private class Reading(val source: Int, val at: Long, var values: DoubleArray) {
        /** 拼进行里了。 */
        var placed = false
    }

    private val offsets = widths.runningFold(0, Int::plus)
    private val row = DoubleArray(widths.sum()) { Double.NaN }
    private var rowStart: Long? = null
    private var last = Long.MIN_VALUE

    /** 这一行里已经有了哪几个数据源的。 */
    private val taken = BooleanArray(widths.size)

    /** 收到了、还没拼的，按 [Reading.at] 从早到晚。 */
    private val waiting = ArrayDeque<Reading>()

    /** 各数据源最近的一条。 */
    private val latest = arrayOfNulls<Reading>(widths.size)

    /** 收到过的读数里最晚的时刻。 */
    private var newest = Long.MIN_VALUE

    /** 上一行之后各数据源收到过读数没有（[collect]）。 */
    private val collected = BooleanArray(widths.size)

    /** 收下一条。[values] 要留一会儿，交进来以后不能再改。 */
    fun add(source: Int, timestampNanos: Long, values: DoubleArray) {
        val before = latest[source]
        val at = if (before == null) timestampNanos else maxOf(timestampNanos, before.at + MIN_GAP_NANOS)
        if (before != null && !before.placed && at - timestampNanos > MIN_GAP_NANOS) {
            before.values = values
        } else {
            val reading = Reading(source, at, values)
            latest[source] = reading
            var i = waiting.size
            while (i > 0 && waiting[i - 1].at > at) i--
            waiting.add(i, reading)
        }
        newest = maxOf(newest, timestampNanos)
        place(newest - SETTLE_NANOS)
    }

    /** 现在是 [nowNanos]：攒够了时间的都写下去。 */
    fun settle(nowNanos: Long) = place(nowNanos - SETTLE_NANOS)

    /** 排在 [until] 以前的都拼进行里：比这还早的不会再来了。 */
    private fun place(until: Long) {
        while (waiting.isNotEmpty() && waiting.first().at <= until) {
            val reading = waiting.removeFirst()
            val source = reading.source
            // 晚到得太多，它那一行早就写下去了的，挪到现在这一行：时间不能倒着走
            val t = maxOf(reading.at, last)
            val start = rowStart
            if (start != null && (taken[source] || t - start >= MIN_GAP_NANOS)) flush()
            if (rowStart == null) {
                rowStart = t
                last = t
            }
            taken[source] = true
            reading.placed = true
            reading.values.copyInto(row, offsets[source], 0, minOf(reading.values.size, widths[source]))
        }
        rowStart?.let { if (until - it >= MIN_GAP_NANOS) flush() }
    }

    private fun flush() {
        val start = rowStart ?: return
        rowStart = null
        taken.fill(false)
        write(start, row)
        row.fill(Double.NaN)
    }

    fun collect(source: Int, values: DoubleArray) {
        collected[source] = true
        windows[source].add(values)
    }

    /** 第 [source] 个数据源收着、还没写的不要了：隔得太久，不能算在下一行的时刻上。 */
    fun drop(source: Int) {
        collected[source] = false
        windows[source].take(DoubleArray(widths[source]), 0)
    }

    /** 第 [source] 个数据源断了：来新读数之前它那几格空着。 */
    fun lost(source: Int) = windows[source].lost()

    /** 到点了：写一行。一个读数都没有时不写；来过读数、只是都没有值的（丢了定位），写一行空的，曲线在这里断开。 */
    fun tick(timestampNanos: Long) {
        val received = collected.any { it }
        collected.fill(false)
        windows.forEachIndexed { i, window -> window.take(row, offsets[i]) }
        if (received || row.any { !it.isNaN() }) write(timestampNanos, row)
        row.fill(Double.NaN)
    }

    /** 录完了：还没写的都写掉。隔一段记一次的，最后不满一段的也写一行；上一行之后没来过读数就不写。 */
    fun finish(timestampNanos: Long) {
        place(Long.MAX_VALUE)
        flush()
        if (collected.any { it }) tick(timestampNanos)
    }

    companion object {
        const val MIN_GAP_NANOS = 10_000_000L

        /** 各数据源的读数最多差这么久送到，再晚的就排不回它那一行了。 */
        const val SETTLE_NANOS = 500_000_000L
    }
}
