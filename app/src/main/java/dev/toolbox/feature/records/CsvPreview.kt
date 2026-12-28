package dev.toolbox.feature.records

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.csvHeader
import java.io.File
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 整段记录降采样后的样子：时间轴分成 [bucketCount] 段，每段每列记最低、最高。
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
    val rows: Long,
    val lastTimeSeconds: Double?,
) {
    val columnCount: Int get() = mins.size

    fun hasRows(bucket: Int): Boolean = hasRows[bucket]

    /** 这一段这一列的最低值；这一段这一列都没有读数时是 NaN。 */
    fun min(column: Int, bucket: Int): Double = mins[column][bucket]

    fun max(column: Int, bucket: Int): Double = maxs[column][bucket]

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
            }
        }
        for (k in half until bucketCount) {
            hasRows[k] = false
            for (c in 0 until columns) {
                mins[c][k] = Double.NaN
                maxs[c][k] = Double.NaN
            }
        }
        width *= 2
        used = (used + 1) / 2
    }

    fun result(): RecordPreview = RecordPreview(
        bucketSeconds = width,
        bucketCount = bucketCount,
        usedBuckets = used,
        hasRows = hasRows.copyOf(),
        mins = Array(columns) { mins[it].copyOf() },
        maxs = Array(columns) { maxs[it].copyOf() },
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

/** 流式读记录的 CSV 做预览：跳过表头（按元数据算出的字节数，表头里可能有带引号的换行），逐行解析，不把文件读进内存。 */
object CsvPreviewReader {

    /** 段数：比屏幕宽得多，横屏大图放大以后还有细节（八小时的记录一段约 4 秒）。每段每列两个数，内存几 MB 以内。 */
    const val BUCKETS = 8_000

    /**
     * @param checkpoint 每读几千行调用一次；协程里传 `{ ensureActive() }`，页面离开时及时停下。
     */
    fun read(file: File, columns: List<RecordColumn>, buckets: Int = BUCKETS, checkpoint: () -> Unit = {}): RecordPreview {
        val sampler = PreviewDownsampler(buckets, columns.size)
        val headerBytes = csvHeader(columns).size.toLong()
        file.inputStream().use { stream ->
            var skipped = 0L
            while (skipped < headerBytes) {
                val n = stream.skip(headerBytes - skipped)
                if (n <= 0) return sampler.result()
                skipped += n
            }
            val reader = stream.reader(Charsets.UTF_8).buffered(1 shl 16)
            val values = DoubleArray(columns.size)
            var count = 0
            while (true) {
                val line = reader.readLine() ?: break
                val t = parseRow(line, values)
                if (t != null) sampler.add(t, values)
                if (++count and 0x1FFF == 0) checkpoint()
            }
        }
        return sampler.result()
    }

    /**
     * 解析一行数据：「秒,值,值…」，空格子或解析不了的格子是 NaN，少了的列补 NaN，多出来的忽略。
     * 返回第一列的秒数；空行或第一列不是数时返回 null。
     */
    fun parseRow(line: String, out: DoubleArray): Double? {
        if (line.isEmpty()) return null
        var start = 0
        var index = -1
        var time: Double? = null
        out.fill(Double.NaN)
        while (start <= line.length) {
            var end = line.indexOf(',', start)
            if (end < 0) end = line.length
            if (index < 0) {
                val plain = plainDecimal(line, start, end)
                time = if (plain.isNaN()) line.substring(start, end).toDoubleOrNull() ?: return null else plain
            } else if (index < out.size && end > start) {
                val plain = plainDecimal(line, start, end)
                out[index] = if (plain.isNaN()) line.substring(start, end).toDoubleOrNull() ?: Double.NaN else plain
            }
            index++
            start = end + 1
            if (index >= out.size) break
        }
        return time
    }

    /**
     * [text] 里 [start] 到 [end] 前这一段「-12.3456」写法的数，和 `toDouble()` 一个结果；别的写法、有效数字太多的是 NaN，
     * 交给标准库。
     *
     * 长的记录有上千万格，一格截一段字符串再交给标准库，光这一步就要很多秒。录下来的数最多九位有效数字，去掉小数点是一个
     * 能精确表示的整数，除以的 10 的几次方也能精确表示，只在相除时舍入一次，得到的就是最近的那个 double。
     */
    internal fun plainDecimal(text: String, start: Int, end: Int): Double {
        val negative = start < end && text[start] == '-'
        var digits = 0L
        // 有效数字（前面的 0 不算）、写了几个数字、小数点后面几位
        var significant = 0
        var written = 0
        var decimals = 0
        var point = false
        for (i in (if (negative) start + 1 else start) until end) {
            val c = text[i]
            if (c == '.') {
                if (point) return Double.NaN
                point = true
                continue
            }
            if (c !in '0'..'9') return Double.NaN
            digits = digits * 10 + (c - '0')
            if (digits != 0L && ++significant > MAX_EXACT_DIGITS) return Double.NaN
            written++
            if (point && ++decimals >= POWERS_OF_TEN.size) return Double.NaN
        }
        if (written == 0) return Double.NaN
        val value = digits / POWERS_OF_TEN[decimals]
        return if (negative) -value else value
    }

    /** 这么多位的整数 double 都能精确表示（2 的 53 次方约 9.007e15）。 */
    private const val MAX_EXACT_DIGITS = 15

    /** 10 的 0 到 22 次方：double 能精确表示的就到 22 次方。 */
    private val POWERS_OF_TEN = DoubleArray(23).also { powers ->
        powers[0] = 1.0
        for (i in 1 until powers.size) powers[i] = powers[i - 1] * 10
    }
}
