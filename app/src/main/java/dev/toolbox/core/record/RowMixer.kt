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
    widths: List<Int>,
    private val windows: List<RowWindow>,
    private val write: Writer,
) {
    /** 传递原始时间戳，不给每一行分配 Long。 */
    fun interface Writer {
        operator fun invoke(timestampNanos: Long, values: DoubleArray)
    }

    /** 每个数据源里的时刻已经递增，单独排队。合行时只按各队第一条的时刻、到达顺序做归并。 */
    private class Lane(val source: Int) : Comparable<Lane> {
        // 500 毫秒、每秒最多 100 行。容量取二的幂，扩容也保持这个条件。
        private var times = LongArray(64)
        private var order = LongArray(times.size)
        private var samples = arrayOfNulls<DoubleArray>(times.size)
        private var head = 0
        private var size = 0
        private var latest = Long.MIN_VALUE
        val at: Long get() = times[head]
        val values: DoubleArray get() = samples[head]!!

        override fun compareTo(other: Lane): Int {
            val byTime = at.compareTo(other.at)
            return if (byTime != 0) byTime else order[head].compareTo(other.order[other.head])
        }

        /** 队列从空变成非空时返回 true，要把它加到待归并的队列里。 */
        fun add(timestamp: Long, values: DoubleArray, ticket: Long): Boolean {
            val time = if (latest == Long.MIN_VALUE) timestamp else maxOf(timestamp, latest + MIN_GAP_NANOS)
            if (size > 0 && time - timestamp > MIN_GAP_NANOS) {
                samples[(head + size - 1) and times.lastIndex] = values
                return false
            }
            if (size == times.size) grow()
            val i = (head + size) and times.lastIndex
            latest = time
            times[i] = time
            order[i] = ticket
            samples[i] = values
            size++
            return size == 1
        }

        fun advance(): Boolean {
            samples[head] = null
            head = (head + 1) and times.lastIndex
            size--
            return size > 0
        }

        private fun grow() {
            val oldHead = head
            val mask = times.lastIndex
            times = LongArray(size * 2) { if (it < size) times[(oldHead + it) and mask] else 0L }
            order = LongArray(size * 2) { if (it < size) order[(oldHead + it) and mask] else 0L }
            samples = Array(size * 2) { if (it < size) samples[(oldHead + it) and mask] else null }
            head = 0
        }
    }

    private val counts = widths.toIntArray()
    private val offsets = IntArray(counts.size + 1).apply {
        for (i in counts.indices) this[i + 1] = this[i] + counts[i]
    }
    private val row = DoubleArray(offsets.last()) { Double.NaN }
    private var hasRow = false
    private var last = Long.MIN_VALUE

    /** 这一行里已经有了哪几个数据源的。 */
    private val taken = BooleanArray(widths.size)

    private val lanes = arrayOfNulls<Lane>(widths.size)
    private var ticket = 0L

    // 叶子按数据源编号，父节点只记两侧中更早的一条。某一列前进时只更新通向根的路径。
    private val base = if (widths.size <= 1) 1 else Integer.highestOneBit(widths.size - 1) * 2
    private val earliest = arrayOfNulls<Lane>(2 * base)

    private fun update(source: Int, next: Lane?) {
        var i = base + source
        earliest[i] = next
        while (i > 1) {
            i = i ushr 1
            val left = earliest[i * 2]
            val right = earliest[i * 2 + 1]
            earliest[i] = if (left == null || right != null && right < left) right else left
        }
    }

    /** 收到过的读数里最晚的时刻。 */
    private var newest = Long.MIN_VALUE

    /** 上一行之后收到过读数（[collect]）。 */
    private var collected = false

    /** 收下一条。[values] 要留一会儿，交进来以后不能再改。 */
    fun add(source: Int, timestampNanos: Long, values: DoubleArray) {
        val lane = lanes[source] ?: Lane(source).also { lanes[source] = it }
        if (lane.add(timestampNanos, values, ticket++)) update(source, lane)
        newest = maxOf(newest, timestampNanos)
        place(newest - SETTLE_NANOS)
    }

    /** 现在是 [nowNanos]：攒够了时间的都写下去。 */
    fun settle(nowNanos: Long) = place(nowNanos - SETTLE_NANOS)

    /** 排在 [until] 以前的都拼进行里：比这还早的不会再来了。 */
    private fun place(until: Long) {
        while (true) {
            val reading = earliest[1] ?: break
            if (reading.at > until) break
            val source = reading.source
            // 晚到得太多，它那一行早就写下去了的，挪到现在这一行：时间不能倒着走
            val t = maxOf(reading.at, last)
            if (hasRow && (taken[source] || t - last >= MIN_GAP_NANOS)) flush()
            if (!hasRow) {
                hasRow = true
                last = t
            }
            taken[source] = true
            reading.values.copyInto(row, offsets[source], 0, minOf(reading.values.size, counts[source]))
            update(source, if (reading.advance()) reading else null)
        }
        if (hasRow && until - last >= MIN_GAP_NANOS) flush()
    }

    private fun flush() {
        if (!hasRow) return
        hasRow = false
        taken.fill(false)
        write(last, row)
        row.fill(Double.NaN)
    }

    fun collect(source: Int, values: DoubleArray) {
        collected = true
        windows[source].add(values)
    }

    /** 第 [source] 个数据源断了：来新读数之前它那几格空着。 */
    fun lost(source: Int) = windows[source].lost()

    /** 到点了：写一行。一个读数都没有时不写；来过读数、只是都没有值的（丢了定位），写一行空的，曲线在这里断开。 */
    fun tick(timestampNanos: Long) {
        val received = collected
        collected = false
        windows.forEachIndexed { i, window -> window.take(row, offsets[i]) }
        // 缺测也是一条读数。完全没有事件时，仍照写「变了才报」的已知值。
        if (received || row.any { !it.isNaN() }) write(timestampNanos, row)
        row.fill(Double.NaN)
    }

    /** 录完了：还没写的都写掉。隔一段记一次的，最后不满一段的也写一行；上一行之后没来过读数就不写。 */
    fun finish(timestampNanos: Long) {
        place(Long.MAX_VALUE)
        flush()
        if (collected) tick(timestampNanos)
    }

    companion object {
        const val MIN_GAP_NANOS = 10_000_000L

        /** 各数据源的读数最多差这么久送到，再晚的就排不回它那一行了。 */
        const val SETTLE_NANOS = 500_000_000L
    }
}
