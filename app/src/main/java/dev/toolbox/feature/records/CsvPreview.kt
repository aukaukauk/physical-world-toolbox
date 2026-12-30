package dev.toolbox.feature.records

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.csvHeader
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

private const val PAGE = 64

/** 连续 64 段。分片不覆盖的时间区间不建表；合并时完全属于一方的页直接转交。 */
internal class PreviewPage(private val columns: Int) {
    val lo = DoubleArray(columns * PAGE) { Double.NaN }
    val hi = DoubleArray(columns * PAGE) { Double.NaN }
    val tail = FloatArray(columns * PAGE) { Float.NaN }

    // 到达顺序和桶的顺序不同时才需要这些编号。零表示还未发生逆序，届时右边较新。
    private var order: LongArray? = null

    private fun orders(): LongArray = order ?: LongArray(tail.size).also { order = it }

    fun forgetOrder() {
        order = null
    }

    fun mark(offset: Int, values: DoubleArray, serial: Long) {
        val age = orders()
        for (c in 0 until columns) if (values[c].isFinite()) age[c * PAGE + offset] = serial
    }

    fun shift(delta: Long) {
        val age = orders()
        for (i in tail.indices) if (!tail[i].isNaN()) age[i] += delta
    }

    fun add(offset: Int, values: DoubleArray) {
        var i = offset
        for (c in 0 until columns) {
            val v = values[c]
            if (v.isFinite()) {
                lo[i] = minIgnoringNaN(lo[i], v)
                hi[i] = maxIgnoringNaN(hi[i], v)
                tail[i] = v.toFloat()
            }
            i += PAGE
        }
    }

    fun absorb(other: PreviewPage) {
        val source = other.order
        val dest = if (source != null) orders() else null
        for (i in lo.indices) {
            lo[i] = minIgnoringNaN(lo[i], other.lo[i])
            hi[i] = maxIgnoringNaN(hi[i], other.hi[i])
            if (!other.tail[i].isNaN()) {
                tail[i] = other.tail[i]
                if (source != null) dest!![i] = source[i]
            }
        }
    }

    /** 前半页可原地折叠，后半页此时已读完，可覆盖。 */
    fun combine(left: PreviewPage?, right: PreviewPage?) {
        val age = if (left?.order != null || right?.order != null) orders() else null
        for (c in 0 until columns) {
            val base = c * PAGE
            for (j in 0 until PAGE) {
                val page = if (j < PAGE / 2) left else right
                val k = base + j
                if (page == null) {
                    lo[k] = Double.NaN
                    hi[k] = Double.NaN
                    tail[k] = Float.NaN
                    if (age != null) age[k] = 0L
                } else {
                    val a = base + (2 * j % PAGE)
                    val z = a + 1
                    lo[k] = minIgnoringNaN(page.lo[a], page.lo[z])
                    hi[k] = maxIgnoringNaN(page.hi[a], page.hi[z])
                    val stamps = page.order
                    val pick = if (page.tail[z].isNaN() || stamps != null && stamps[a] > stamps[z]) a else z
                    tail[k] = page.tail[pick]
                    if (age != null) age[k] = stamps?.get(pick) ?: 0L
                }
            }
        }
    }

    fun copy(): PreviewPage = PreviewPage(columns).also {
        lo.copyInto(it.lo)
        hi.copyInto(it.hi)
        tail.copyInto(it.tail)
    }
}

private fun minIgnoringNaN(a: Double, b: Double) = when {
    a.isNaN() -> b
    b.isNaN() -> a
    else -> min(a, b)
}

private fun maxIgnoringNaN(a: Double, b: Double) = when {
    a.isNaN() -> b
    b.isNaN() -> a
    else -> max(a, b)
}

/**
 * 整段记录降采样后的样子：时间轴分成 [bucketCount] 段，每段每列记最低、最高和最后一个。
 * 只有用到的前 [usedBuckets] 段有意义；[hasRows] 为 false 的段里没有任何一行（录制中间没有读数）。
 *
 * @property bucketSeconds 每段多少秒，从 0（开始录制）算起。
 * @property rows 读到的数据行数。
 * @property lastTimeSeconds 最后一行的时间（秒）；没有行时为 null。没正常结束的记录用它当「数据跨度」。
 */
class RecordPreview internal constructor(
    val bucketSeconds: Double,
    val bucketCount: Int,
    val usedBuckets: Int,
    private val hasRows: BooleanArray,
    val columnCount: Int,
    private val pages: Array<PreviewPage?>,
    val rows: Long,
    val lastTimeSeconds: Double?,
) {
    fun hasRows(bucket: Int): Boolean = hasRows[bucket]

    /** 这一段这一列的最低值；这一段这一列都没有读数时是 NaN。 */
    fun min(column: Int, bucket: Int): Double =
        pages[bucket / PAGE]?.lo?.get(column * PAGE + bucket % PAGE) ?: Double.NaN

    fun max(column: Int, bucket: Int): Double =
        pages[bucket / PAGE]?.hi?.get(column * PAGE + bucket % PAGE) ?: Double.NaN

    /** 这一段这一列最后来的那个值，只用来画图；没有读数时是 NaN。 */
    fun last(column: Int, bucket: Int): Float =
        pages[bucket / PAGE]?.tail?.get(column * PAGE + bucket % PAGE) ?: Float.NaN

    /** 这一段的中点（秒）。 */
    fun centerSeconds(bucket: Int): Double = (bucket + 0.5) * bucketSeconds

    /** 这一列整段的最低、最高；一个读数都没有时为 null。 */
    fun range(column: Int): Pair<Double, Double>? {
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (page in pages) {
            if (page == null) continue
            for (i in column * PAGE until (column + 1) * PAGE) {
                val a = page.lo[i]
                val z = page.hi[i]
                if (!a.isNaN()) lo = min(lo, a)
                if (!z.isNaN()) hi = max(hi, z)
            }
        }
        return if (lo <= hi) lo to hi else null
    }
}

/**
 * 一遍扫完、内存固定的降采样：段宽从 [initialBucketSeconds] 起，时间超出 [bucketCount] 段时段宽翻倍、相邻两段合并。
 * 所以不用先知道整段多长（没正常结束的记录不知道结束时间），文件多大都只占 列数 × 段数 的内存。纯计算，单元测试覆盖。
 *
 * @param bucketCount 段数，必须是偶数。
 */
class PreviewDownsampler(
    private val bucketCount: Int,
    private val columns: Int,
    initialBucketSeconds: Double = 0.01,
) {
    init {
        require(bucketCount >= 2 && bucketCount % 2 == 0) { "段数必须是正偶数" }
    }

    private var width = initialBucketSeconds
    private val hasRows = BooleanArray(bucketCount)
    private val pages = arrayOfNulls<PreviewPage>((bucketCount + PAGE - 1) / PAGE)
    private var used = 0
    private var rows = 0L
    private var last = Double.NaN
    private var serial = 0L

    /** 加一行。时间不是有限的非负数时只计行数。[values] 里 NaN 表示这一格没有读数。 */
    fun add(timeSeconds: Double, values: DoubleArray) {
        rows++
        if (!timeSeconds.isFinite() || timeSeconds < 0) return
        last = if (last.isNaN()) timeSeconds else max(last, timeSeconds)
        var b = floor(timeSeconds / width)
        while (b >= bucketCount) {
            merge()
            b = floor(timeSeconds / width)
        }
        val i = b.toInt()
        hasRows[i] = true
        if (i + 1 > used) used = i + 1
        val page = i / PAGE
        val block = pages[page] ?: PreviewPage(columns).also { pages[page] = it }
        block.add(i % PAGE, values)
        // 同桶覆盖天然按文件顺序。若较早的桶收到更晚的行，合并时需逐列判定谁最后到。
        if (serial != 0L || i + 1 < used) block.mark(i % PAGE, values, ++serial)
    }

    private fun merge() {
        val next = (used + 1) / 2
        for (i in 0 until next) hasRows[i] = hasRows[i * 2] || hasRows[i * 2 + 1]
        hasRows.fill(false, next, used)
        val count = (used + PAGE - 1) / PAGE
        val remaining = (count + 1) / 2
        for (i in 0 until remaining) {
            val left = pages[2 * i]
            val right = if (2 * i + 1 < count) pages[2 * i + 1] else null
            val merged = left ?: right?.let { PreviewPage(columns) }
            merged?.combine(left, right)
            pages[i] = merged
        }
        pages.fill(null, remaining, count)
        width *= 2
        used = next
    }

    /**
     * 并进后面另一份扫出来的（段数、列数、起始段宽都一样），那一份之后不能再用。段宽都是起始段宽翻若干倍，先翻到一样宽再逐段合并，
     * 结果和这些行从头到尾一份扫下来一样。
     */
    fun absorb(other: PreviewDownsampler) {
        require(bucketCount == other.bucketCount && columns == other.columns) { "两份的段数、列数不一样" }
        while (width < other.width) merge()
        while (other.width < width) other.merge()
        val first = other.hasRows.indexOfFirst { it }
        val reversed = first >= 0 && first + 1 < used
        val offset = if (reversed || serial != 0L || other.serial != 0L) serial + 1 else 0L
        serial = offset + other.serial
        for (k in 0 until other.used) hasRows[k] = hasRows[k] || other.hasRows[k]
        for (k in pages.indices) {
            val right = other.pages[k] ?: continue
            if (offset != 0L) right.shift(offset)
            val left = pages[k]
            if (left == null) pages[k] = right else left.absorb(right)
            other.pages[k] = null
        }
        used = max(used, other.used)
        rows += other.rows
        last = maxIgnoringNaN(last, other.last)
    }

    /** 调用方还能继续添加读数，给出独立快照。 */
    fun result(): RecordPreview = snapshot(copy = true)

    /** 只给读文件的最后一步：把数组交给预览，以后不能再操作这个采样器。 */
    internal fun takeResult(): RecordPreview {
        if (serial != 0L) for (page in pages) page?.forgetOrder()
        return snapshot(copy = false)
    }

    private fun snapshot(copy: Boolean): RecordPreview = RecordPreview(
        bucketSeconds = width,
        bucketCount = bucketCount,
        usedBuckets = used,
        hasRows = if (copy) hasRows.copyOf() else hasRows,
        columnCount = columns,
        pages = if (copy) Array(pages.size) { pages[it]?.copy() } else pages,
        rows = rows,
        lastTimeSeconds = last.takeUnless { it.isNaN() },
    )
}

/**
 * 流式读记录的 CSV 做预览：跳过表头（按元数据算出的字节数，表头里可能有带引号的换行），逐行解析，不把文件读进内存。
 *
 * 录了一整夜的有一两 GB：直接在读进来的字节上认数，不一行行转成字符串；大文件按大小分成几份同时扫，扫完再并起来。
 */
object CsvPreviewReader {

    /**
     * 段数：比屏幕宽得多，横屏大图放大以后还有细节（八小时的记录一段约 4 秒）。每段每列三个数，内存几 MB 以内（分几份扫时乘上份数）。
     */
    const val BUCKETS = 8_000

    /** 最多分几份、一份至少多大。再小的分开扫省不下时间。 */
    private const val MAX_PARTS = 4
    private const val PART_BYTES = 4L * 1024 * 1024

    /** 一次读多少字节。 */
    private const val BLOCK_BYTES = 256 * 1024

    // 同一时刻可能有多份分桶表和输入块，给 GC、录制和页面留出余量。
    internal fun maxParts(columns: Int, buckets: Int, blockBytes: Int, heapBytes: Long): Int {
        val tableBytes = buckets.toLong() * (columns * 20L + 1L)
        val bytes = tableBytes + blockBytes + columns * 128L
        return (heapBytes / 4 / bytes).coerceIn(1L, MAX_PARTS.toLong()).toInt()
    }

    // 用末尾的一条完整记录预估所有分片都要达到的段宽，避免从 10 ms 开始反复合并。
    // 不依赖按时间排序；更早的行时间更大时，仍由 add() 按相同规则扩大段宽。
    private fun initialWidth(file: File, header: Long, length: Long, buckets: Int): Double {
        var width = 0.01
        if (length < BLOCK_BYTES || buckets < 2) return width
        val tail = ByteArray(4096)
        RandomAccessFile(file, "r").use { input ->
            input.seek(header + length - tail.size)
            if (input.read(tail) != tail.size) return width
        }
        // 若有半行，跳过它和空行，从最后一条有两端分隔符的记录取时间。
        var end = tail.lastIndex
        while (end >= 0 && !lineBreak(tail[end])) end--
        while (end > 0 && lineBreak(tail[end - 1])) end--
        var start = end
        while (start > 0 && !lineBreak(tail[start - 1])) start--
        if (start <= 0) return width
        val seconds = parseRow(tail, start, end, DoubleArray(0))
        if (seconds.isFinite()) while (floor(seconds / width) >= buckets) width *= 2
        return width
    }

    /** 取消时（页面离开）及时停下。 */
    suspend fun read(
        file: File, columns: List<RecordColumn>, buckets: Int = BUCKETS, limitBytes: Long = Long.MAX_VALUE,
    ): RecordPreview = read(file, columns, buckets, PART_BYTES, BLOCK_BYTES, limitBytes)

    /** @param partBytes 一份至少多大。单元测试里换成很小的。 */
    internal suspend fun read(
        file: File, columns: List<RecordColumn>, buckets: Int, partBytes: Long, blockBytes: Int, limitBytes: Long = Long.MAX_VALUE,
    ): RecordPreview = coroutineScope {
        val header = csvHeader(columns).size.toLong()
        val length = (minOf(file.length(), limitBytes) - header).coerceAtLeast(0)
        val width = initialWidth(file, header, length, buckets)
        val bound = maxParts(columns.size, buckets, blockBytes, Runtime.getRuntime().maxMemory())
        val parts = (length / partBytes).coerceIn(1, bound.toLong())
        fun edge(part: Int) = header + length * part / parts
        List(parts.toInt()) { i ->
            async {
                PreviewDownsampler(buckets, columns.size, width).also { sampler ->
                    lines(file, edge(i), edge(i + 1), midway = i > 0, blockBytes, limitBytes, sampler, DoubleArray(columns.size))
                }
            }
        }.awaitAll().reduce { all, part -> all.also { it.absorb(part) } }.takeResult()
    }

    /**
     * 依次给出开头在 [from] 到 [until] 前的每一行（空行不给），跨过 [until] 的那一行也归这一份。
     *
     * @param midway [from] 可能在一行中间：那半行归前一份。
     */
    private fun CoroutineScope.lines(
        file: File, from: Long, until: Long, midway: Boolean, blockBytes: Int, limitBytes: Long,
        sampler: PreviewDownsampler, values: DoubleArray,
    ) {
        if (from >= until) return
        RandomAccessFile(file, "r").use { input ->
            var block = ByteArray(blockBytes)
            // 本应用的 CSV 每格即使写成最小非零 double 的普通小数也不到 340 字节。
            // 保留充足余量，避免损坏的长段（例如整段读成零）让缓冲区无限倍增。
            val maxRow = maxOf(BLOCK_BYTES.toLong(), 512L * (values.size + 1L))
            // 往回多读一个字节：它是换行的话，[from] 正好是一行的开头
            var skipping = midway
            // block 开头在文件里的位置
            var position = if (midway) from - 1 else from
            input.seek(position)
            // block 里前面这些是上次剩下的半行
            var kept = 0
            while (true) {
                ensureActive()
                // 文件长度异常时，最后一条半行即使碰巧能解析成数字也不能进曲线。
                val remaining = limitBytes - position - kept
                if (remaining <= 0) return
                val read = input.read(block, kept, minOf((block.size - kept).toLong(), remaining).toInt())
                val size = kept + max(read, 0)
                // 从块尾回退到最后一个完整行，只把一条跨块的尾巴留到下一次。
                // 文件正常结束时容许最后一行没有换行；limitBytes 截断时沿用只读完整行的规则。
                var limit = size
                if (read >= 0) while (limit > 0 && !lineBreak(block[limit - 1])) limit--
                var start = 0
                while (start < limit) {
                    if (skipping) {
                        while (start < limit && !lineBreak(block[start])) start++
                        skipping = false
                    } else if (!lineBreak(block[start])) {
                        start = fields(block, start, limit, values) { time ->
                            if (!time.isNaN()) sampler.add(time, values)
                        }
                    }
                    start++
                    if (start < limit && block[start] == LINE_FEED) start++
                    if (position + start >= until) return
                }
                if (read < 0) return
                block.copyInto(block, 0, start, size)
                position += start
                kept = size - start
                if (kept == block.size) {
                    if (kept >= maxRow) throw IOException("录制数据行过长")
                    block = block.copyOf(minOf(kept * 2L, maxRow).toInt())
                }
            }
        }
    }

    /**
     * 解析 [text] 里 [start] 到 [end] 前的一行数据：「秒,值,值…」，空格子或解析不了的格子是 NaN，少了的列补 NaN，多出来的忽略。
     * 返回第一列的秒数；空行或第一列不是数时返回 NaN。
     */
    internal fun parseRow(text: ByteArray, start: Int, end: Int, out: DoubleArray): Double {
        var seconds = Double.NaN
        fields(text, start, end, out) { seconds = it }
        return seconds
    }

    private fun lineBreak(byte: Byte): Boolean = byte == LINE_FEED || byte == CARRIAGE_RETURN
    private fun delimiter(byte: Byte): Boolean = byte == COMMA || lineBreak(byte)

    /** 一趟同时找分隔符、解析普通小数，返回行末位置。调用方只传入完整行。 */
    private inline fun fields(text: ByteArray, start: Int, end: Int, out: DoubleArray, accept: (Double) -> Unit): Int {
        var time = Double.NaN
        var from = start
        var index = -1
        var to = start
        while (from <= end && index < out.size) {
            if (index >= 0 && from < end && text[from] == COMMA) {
                out[index++] = Double.NaN
                to = from++
                continue
            }
            val negative = from < end && text[from] == MINUS
            val first = if (negative) from + 1 else from
            to = first
            var digits = 0L
            while (to < end) {
                val digit = text[to] - ZERO
                if (digit !in 0..9) break
                digits = digits * 10 + digit
                to++
            }
            var decimals = 0
            val point = to < end && text[to] == POINT
            if (point) {
                val fraction = ++to
                while (to < end) {
                    val digit = text[to] - ZERO
                    if (digit !in 0..9) break
                    digits = digits * 10 + digit
                    to++
                }
                decimals = to - fraction
            }
            val count = to - first - if (point) 1 else 0
            val value = when {
                count in 1..MAX_EXACT_DIGITS && (to == end || delimiter(text[to])) ->
                    (if (negative) -digits.toDouble() else digits.toDouble()) / POWERS_OF_TEN[decimals]
                else -> {
                    // 非普通小数、位数过多（包括整数累加可能溢出的情况），重新按完整字段判断。
                    while (to < end && !delimiter(text[to])) to++
                    decimal(text, from, to)
                }
            }
            if (index < 0) {
                time = value
                if (time.isNaN()) break
            } else {
                out[index] = value
            }
            index++
            if (to == end || text[to] != COMMA) break
            from = to + 1
        }
        if (index < out.size) out.fill(Double.NaN, maxOf(0, index))
        accept(time)
        while (to < end && !lineBreak(text[to])) to++
        return to
    }

    private fun decimal(text: ByteArray, start: Int, end: Int): Double {
        if (start == end) return Double.NaN
        val plain = plainDecimal(text, start, end)
        return if (plain.isNaN()) String(text, start, end - start, Charsets.UTF_8).toDoubleOrNull() ?: Double.NaN else plain
    }

    /**
     * [text] 里 [start] 到 [end] 前这一段「-12.3456」写法的数，和 `toDouble()` 一个结果；别的写法、有效数字太多的是 NaN，
     * 交给标准库。
     *
     * 长的记录有上亿格，一格截一段字符串再交给标准库，光这一步就要很多秒。录下来的数最多九位有效数字，去掉小数点是一个
     * 能精确表示的整数，除以的 10 的几次方也能精确表示，只在相除时舍入一次，得到的就是最近的那个 double。
     */
    internal fun plainDecimal(text: ByteArray, start: Int, end: Int): Double {
        val negative = start < end && text[start] == MINUS
        var digits = 0L
        // 有效数字（前面的 0 不算）、写了几个数字、小数点后面几位
        var significant = 0
        var written = 0
        var decimals = 0
        var point = false
        for (i in (if (negative) start + 1 else start) until end) {
            val c = text[i]
            if (c == POINT) {
                if (point) return Double.NaN
                point = true
                continue
            }
            val digit = c - ZERO
            if (digit !in 0..9) return Double.NaN
            digits = digits * 10 + digit
            if (digits != 0L && ++significant > MAX_EXACT_DIGITS) return Double.NaN
            written++
            if (point && ++decimals >= POWERS_OF_TEN.size) return Double.NaN
        }
        if (written == 0) return Double.NaN
        val value = digits / POWERS_OF_TEN[decimals]
        return if (negative) -value else value
    }

    private const val LINE_FEED = '\n'.code.toByte()
    private const val CARRIAGE_RETURN = '\r'.code.toByte()
    private const val COMMA = ','.code.toByte()
    private const val MINUS = '-'.code.toByte()
    private const val POINT = '.'.code.toByte()
    private const val ZERO = '0'.code.toByte()

    /** 这么多位的整数 double 都能精确表示（2 的 53 次方约 9.007e15）。 */
    private const val MAX_EXACT_DIGITS = 15

    /** 10 的 0 到 22 次方：double 能精确表示的就到 22 次方。 */
    private val POWERS_OF_TEN = DoubleArray(23).also { powers ->
        powers[0] = 1.0
        for (i in 1 until powers.size) powers[i] = powers[i - 1] * 10
    }
}
