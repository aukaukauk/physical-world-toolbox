package dev.toolbox.feature.records

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.csvHeader
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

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
    private val mins: Array<DoubleArray>,
    private val maxs: Array<DoubleArray>,
    private val lasts: Array<FloatArray>,
    val rows: Long,
    val lastTimeSeconds: Double?,
) {
    val columnCount: Int get() = mins.size

    fun hasRows(bucket: Int): Boolean = hasRows[bucket]

    /** 这一段这一列的最低值；这一段这一列都没有读数时是 NaN。 */
    fun min(column: Int, bucket: Int): Double = mins[column][bucket]

    fun max(column: Int, bucket: Int): Double = maxs[column][bucket]

    /** 这一段这一列最后来的那个值，只用来画图；没有读数时是 NaN。 */
    fun last(column: Int, bucket: Int): Float = lasts[column][bucket]

    /** 这一段的中点（秒）。 */
    fun centerSeconds(bucket: Int): Double = (bucket + 0.5) * bucketSeconds

    /** 这一列整段的最低、最高；一个读数都没有时为 null。 */
    fun range(column: Int): Pair<Double, Double>? {
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (b in 0 until usedBuckets) {
            val a = mins[column][b]
            val z = maxs[column][b]
            if (!a.isNaN()) lo = min(lo, a)
            if (!z.isNaN()) hi = max(hi, z)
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
    private val mins = Array(columns) { DoubleArray(bucketCount) { Double.NaN } }
    private val maxs = Array(columns) { DoubleArray(bucketCount) { Double.NaN } }
    private val lasts = Array(columns) { FloatArray(bucketCount) { Float.NaN } }
    private var used = 0
    private var rows = 0L
    private var last = Double.NaN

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
        for (c in 0 until columns) {
            val v = values[c]
            if (v.isNaN() || v.isInfinite()) continue
            val lo = mins[c][i]
            mins[c][i] = if (lo.isNaN()) v else min(lo, v)
            val hi = maxs[c][i]
            maxs[c][i] = if (hi.isNaN()) v else max(hi, v)
            lasts[c][i] = v.toFloat()
        }
    }

    private fun merge() {
        val half = bucketCount / 2
        for (k in 0 until half) {
            val a = 2 * k
            val z = a + 1
            hasRows[k] = hasRows[a] || hasRows[z]
            for (c in 0 until columns) {
                mins[c][k] = minIgnoringNaN(mins[c][a], mins[c][z])
                maxs[c][k] = maxIgnoringNaN(maxs[c][a], maxs[c][z])
                lasts[c][k] = if (lasts[c][z].isNaN()) lasts[c][a] else lasts[c][z]
            }
        }
        for (k in half until bucketCount) {
            hasRows[k] = false
            for (c in 0 until columns) {
                mins[c][k] = Double.NaN
                maxs[c][k] = Double.NaN
                lasts[c][k] = Float.NaN
            }
        }
        width *= 2
        used = (used + 1) / 2
    }

    /**
     * 并进后面另一份扫出来的（段数、列数、起始段宽都一样），那一份之后不能再用。段宽都是起始段宽翻若干倍，先翻到一样宽再逐段合并，
     * 结果和这些行从头到尾一份扫下来一样。
     */
    fun absorb(other: PreviewDownsampler) {
        require(bucketCount == other.bucketCount && columns == other.columns) { "两份的段数、列数不一样" }
        while (width < other.width) merge()
        while (other.width < width) other.merge()
        for (k in 0 until other.used) {
            hasRows[k] = hasRows[k] || other.hasRows[k]
            for (c in 0 until columns) {
                mins[c][k] = minIgnoringNaN(mins[c][k], other.mins[c][k])
                maxs[c][k] = maxIgnoringNaN(maxs[c][k], other.maxs[c][k])
                if (!other.lasts[c][k].isNaN()) lasts[c][k] = other.lasts[c][k]
            }
        }
        used = max(used, other.used)
        rows += other.rows
        last = maxIgnoringNaN(last, other.last)
    }

    fun result(): RecordPreview = RecordPreview(
        bucketSeconds = width,
        bucketCount = bucketCount,
        usedBuckets = used,
        hasRows = hasRows.copyOf(),
        mins = Array(columns) { mins[it].copyOf() },
        maxs = Array(columns) { maxs[it].copyOf() },
        lasts = Array(columns) { lasts[it].copyOf() },
        rows = rows,
        lastTimeSeconds = last.takeUnless { it.isNaN() },
    )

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

    /** 取消时（页面离开）及时停下。 */
    suspend fun read(file: File, columns: List<RecordColumn>, buckets: Int = BUCKETS): RecordPreview =
        read(file, columns, buckets, PART_BYTES, BLOCK_BYTES)

    /** @param partBytes 一份至少多大。单元测试里换成很小的。 */
    internal suspend fun read(file: File, columns: List<RecordColumn>, buckets: Int, partBytes: Long, blockBytes: Int): RecordPreview = coroutineScope {
        val header = csvHeader(columns).size.toLong()
        val length = (file.length() - header).coerceAtLeast(0)
        val parts = (length / partBytes).coerceIn(1, MAX_PARTS.toLong())
        fun edge(part: Int) = header + length * part / parts
        List(parts.toInt()) { i ->
            async {
                PreviewDownsampler(buckets, columns.size).also { sampler ->
                    val values = DoubleArray(columns.size)
                    lines(file, edge(i), edge(i + 1), midway = i > 0, blockBytes) { text, start, end ->
                        val time = parseRow(text, start, end, values)
                        if (!time.isNaN()) sampler.add(time, values)
                    }
                }
            }
        }.awaitAll().reduce { all, part -> all.also { it.absorb(part) } }.result()
    }

    /**
     * 依次给出开头在 [from] 到 [until] 前的每一行（空行不给），跨过 [until] 的那一行也归这一份。
     *
     * @param midway [from] 可能在一行中间：那半行归前一份。
     */
    private inline fun CoroutineScope.lines(
        file: File, from: Long, until: Long, midway: Boolean, blockBytes: Int, row: (text: ByteArray, start: Int, end: Int) -> Unit,
    ) {
        RandomAccessFile(file, "r").use { input ->
            var block = ByteArray(blockBytes)
            // 往回多读一个字节：它是换行的话，[from] 正好是一行的开头
            var skipping = midway
            // block 开头在文件里的位置
            var position = if (midway) from - 1 else from
            input.seek(position)
            // block 里前面这些是上次剩下的半行
            var kept = 0
            while (true) {
                ensureActive()
                val read = input.read(block, kept, block.size - kept)
                val size = kept + max(read, 0)
                var start = 0
                // 读到头了：最后一行后面可能没有换行，当作有
                for (i in kept until if (read < 0) size + 1 else size) {
                    if (i < size && block[i] != LINE_FEED && block[i] != CARRIAGE_RETURN) continue
                    if (!skipping && i > start) row(block, start, i)
                    skipping = false
                    start = i + 1
                    if (position + start >= until) return
                }
                if (read < 0) return
                block.copyInto(block, 0, start, size)
                position += start
                kept = size - start
                // 一行比一块还长
                if (kept == block.size) block = block.copyOf(block.size * 2)
            }
        }
    }

    /**
     * 解析 [text] 里 [start] 到 [end] 前的一行数据：「秒,值,值…」，空格子或解析不了的格子是 NaN，少了的列补 NaN，多出来的忽略。
     * 返回第一列的秒数；空行或第一列不是数时返回 NaN。
     */
    internal fun parseRow(text: ByteArray, start: Int, end: Int, out: DoubleArray): Double {
        out.fill(Double.NaN)
        var time = Double.NaN
        var from = start
        var index = -1
        while (from <= end && index < out.size) {
            var to = from
            while (to < end && text[to] != COMMA) to++
            if (index < 0) {
                time = decimal(text, from, to)
                if (time.isNaN()) return time
            } else {
                out[index] = decimal(text, from, to)
            }
            index++
            from = to + 1
        }
        return time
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
