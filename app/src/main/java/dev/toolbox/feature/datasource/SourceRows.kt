package dev.toolbox.feature.datasource

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.HISTORY_WINDOW_NANOS
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/*
 * 数据源页录制、导出共用的纯逻辑：一行读数、最近 10 秒的行、节流、导出 CSV 的写法。单元测试覆盖。
 *
 * 每个数据源页在吃每一条读数的地方把它填成一行（列和录制的列一样），同一行既交给录制器（在录时），
 * 也放进 [RecentRows]：「导出 CSV」导出的就是这里最近 10 秒（和曲线同一个时间窗）的行，表头和录制的一样。
 */

/** 一行：时刻（读数自带的 `elapsedRealtimeNanos`）和各列的值（没有读数是 NaN）。 */
class TimedRow(val nanos: Long, val values: DoubleArray)

/** 导出的时间窗：和曲线一样是最近 10 秒。 */
const val EXPORT_WINDOW_NANOS: Long = HISTORY_WINDOW_NANOS

/** 最多留多少行。行在进来之前已经节流到每秒最多约 100 行，10 秒约 1000 行，这里留出余量。 */
const val RECENT_ROWS_CAPACITY: Int = 2_048

/**
 * 最近 [windowNanos] 之内的行（导出 CSV 的内容）。线程安全：读数线程上 [add]，导出时在别的线程上 [snapshot]。
 *
 * - 时间戳不比上一行新的行丢掉（重新订阅时数据源重放的旧读数）。
 * - 比最新一行早 [windowNanos] 以上的行丢掉；超过 [capacity] 时丢最旧的。
 * - 每行原样保存，不抽稀、不补点：导出的是收到的读数本身。
 *
 * @param width 每行几列；[add] 的数组长度必须等于它。
 */
class RecentRows(
    val width: Int,
    val windowNanos: Long = EXPORT_WINDOW_NANOS,
    val capacity: Int = RECENT_ROWS_CAPACITY,
) {
    init {
        require(width >= 1) { "至少一列" }
        require(capacity >= 1) { "容量至少 1" }
    }

    private val lock = Any()
    private val rows = ArrayDeque<TimedRow>()

    val size: Int get() = synchronized(lock) { rows.size }

    /** 加一行（数组会被复制）。返回收下了没有。 */
    fun add(nanos: Long, values: DoubleArray): Boolean {
        require(values.size == width) { "列数不对：${values.size} ≠ $width" }
        synchronized(lock) {
            val last = rows.lastOrNull()
            if (last != null && nanos <= last.nanos) return false
            rows.addLast(TimedRow(nanos, values.copyOf()))
            while (rows.size > capacity) rows.removeFirst()
            val start = nanos - windowNanos
            while (rows.first().nanos < start) rows.removeFirst()
            return true
        }
    }

    /** 当前内容的拷贝，从旧到新。 */
    fun snapshot(): List<TimedRow> = synchronized(lock) { rows.toList() }

    fun clear() = synchronized(lock) { rows.clear() }
}

/**
 * 每 [intervalNanos] 最多放行一次，时间戳是读数自带的。时间戳没有比上一次放行的新（重放的旧读数）时不放行。
 * 一个读数流一份，在同一个线程上按顺序调用。
 */
class RowThrottle(private val intervalNanos: Long) {
    private var last: Long? = null

    fun reset() {
        last = null
    }

    fun tryPass(timestampNanos: Long): Boolean {
        val previous = last
        if (previous != null && timestampNanos - previous < intervalNanos) return false
        last = timestampNanos
        return true
    }
}

/** 传感器、麦克风这类快的数据源，每秒最多录约 100 行：两行至少隔 10 ms。 */
const val FAST_ROW_INTERVAL_NANOS: Long = 10_000_000L

/** 可空的数转成格子里的值：null 和非有限值是 NaN（CSV 里是空格子）。 */
internal fun Float?.orNaN(): Double = if (this != null && isFinite()) toDouble() else Double.NaN

internal fun Int?.orNaN(): Double = this?.toDouble() ?: Double.NaN

/**
 * 「导出 CSV」的文件内容。纯函数，单元测试覆盖。
 *
 * 写法和录制记录的 CSV 一样：UTF-8 带 BOM、CRLF，第一行表头（「名称 (单位)」），之后每行一条读数；
 * 数值是普通十进制（9 位有效数字，不用科学计数法），没有读数（NaN、无穷大）的格子留空；含逗号、引号、换行的表头按 RFC 4180 加引号。
 * 第一列是从这份导出的第一行算起的秒数（录制记录的第一列是从开始录制算起的秒数）。
 */
object SourceCsv {

    /** 第一列的表头。 */
    const val TIME_HEADER = "从第一行起的时间 (s)"

    private val precision = MathContext(9, RoundingMode.HALF_UP)

    fun build(columns: List<RecordColumn>, rows: List<TimedRow>): String = buildString {
        append('\uFEFF')
        append(TIME_HEADER)
        for (c in columns) {
            append(',')
            append(escape(header(c)))
        }
        append("\r\n")
        val origin = rows.firstOrNull()?.nanos ?: 0L
        for (row in rows) {
            require(row.values.size == columns.size) { "列数不对：${row.values.size} ≠ ${columns.size}" }
            append(seconds(row.nanos - origin))
            for (v in row.values) {
                append(',')
                append(number(v))
            }
            append("\r\n")
        }
    }

    /** 「名称 (单位)」，没有单位时只有名称。和录制记录的表头一样。 */
    fun header(column: RecordColumn): String =
        column.unit?.takeIf { it.isNotBlank() }?.let { "${column.label} ($it)" } ?: column.label

    /** 秒，六位小数（微秒）。 */
    fun seconds(nanos: Long): String = BigDecimal.valueOf(nanos, 9).setScale(6, RoundingMode.HALF_UP).toPlainString()

    /** 9 位有效数字，去掉末尾的 0，不用科学计数法；非有限值是空字符串。 */
    fun number(value: Double): String {
        if (!value.isFinite()) return ""
        if (value == 0.0) return "0"
        return BigDecimal.valueOf(value).round(precision).stripTrailingZeros().toPlainString()
    }

    fun escape(field: String): String =
        if (field.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
            "\"" + field.replace("\"", "\"\"") + "\""
        } else {
            field
        }
}
