package dev.toolbox.feature.records

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.core.record.RecordGap
import dev.toolbox.core.record.RowMixer
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.TimeSeriesBuffer
import java.util.Locale

/** 选项上写什么。 */
sealed interface ChoiceLabel {
    /** X / Y / Z 画在一起。 */
    data object All : ChoiceLabel

    data class Text(val text: String) : ChoiceLabel

    /** 几个数据源一起录的：写数据源的名字。 */
    data class Source(val key: SourceKey) : ChoiceLabel

    /** 一个工具的名字。 */
    data class Tool(val id: ToolId) : ChoiceLabel
}

/**
 * 详情页曲线上面的一个选项：画哪几列。
 *
 * @property columns 列的下标；三条时是 X / Y / Z。
 * @property bridges 空格子不算断：几个数据源一起录时，别的数据源来了一行，这一列本来就是空的。
 *   一个数据源的记录里空格子是真的没有读数，曲线断开。
 * @property holds 「变了才报」的数据源：隔很久才来下一个读数，中间是没变。
 * @property gaps 它的数据源断开过的几段：不知道变没变，曲线在这里断开。
 * @property segment 段号列。同一数据源中途重新定零、失去定位时不能跨段连线。旧记录没有这一列。
 */
data class ChartChoice(
    val label: ChoiceLabel,
    val columns: List<Int>,
    val bridges: Boolean = false,
    val holds: Boolean = false,
    val gaps: List<RecordGap> = emptyList(),
    val segment: Int? = null,
) {
    /** 最后一个读数以后接着画平的：后面没有新读数是没变（光线），或者正好轮到别的数据源。 */
    val goesOn: Boolean get() = bridges || holds
}

/** 整段曲线怎么画：有哪些选项、放大到哪一段、时间怎么写。纯计算，单元测试覆盖。 */
object RecordChart {

    /** 几个数据源一起录的，各列的标识前面加「s序号_」。 */
    fun prefixed(source: Int, column: RecordColumn): RecordColumn = column.copy(key = "s${source}_${column.key}")

    private val PREFIX = Regex("s(\\d+)_(.+)")
    private val AXES = listOf("x", "y", "z")

    /** 说明一条读数可不可信、有多长的列：在 CSV 里有用，画成曲线没有意思。 */
    private val NOT_DRAWN = setOf("accuracy", "array_length", "angle_segment", "speed_mps_segment")

    private val ON_CHANGE = setOf(DataSourceId.LIGHT.key, DataSourceId.PROXIMITY.key, DataSourceId.CELLULAR.key)

    /** 是不是变了才报的数据源。传感器要问手机才知道，手机上没有它时按这几个常见的认。 */
    fun reportsOnChange(key: SourceKey, sensor: SensorEntry? = null): Boolean = sensor?.reportsOnChange ?: (key in ON_CHANGE)

    /** 隔了这么久没有新读数才当作一直没变、画成平的，再短的直接连过去。 */
    private const val HOLD_MILLIS = 1_000L

    /**
     * 第 [source] 个数据源叫什么。厂商私有的传感器从键里只看得出系统给的英文名，列名开头写着录的时候用的中文名。
     */
    fun sourceLabel(source: Int, key: SourceKey, columns: List<RecordColumn>, tool: ToolId? = null): ChoiceLabel {
        if (tool != null) return ChoiceLabel.Tool(tool)
        val own = columns.firstOrNull { PREFIX.matchEntire(it.key)?.groupValues?.get(1)?.toIntOrNull() == source } ?: columns.firstOrNull()
        return if (key is SourceKey.Sensor && own != null) ChoiceLabel.Text(own.label.substringBefore(' ')) else ChoiceLabel.Source(key)
    }

    /**
     * 有 X / Y / Z 的第一个是「全部」，后面一列一个；几个数据源一起录的一个数据源一个。
     * 编码、开关一类没有单位的列，只有在全都没有单位时才列出来。
     *
     * @param sources 记录来自哪几个数据源（[RecordOrigin.Source.keys]）。
     * @param tools 和 [sources] 一一对应，见 [RecordOrigin.Source.tools]。
     * @param gaps 录制中断开过的几段。
     * @param onChange 变了才报的数据源（[reportsOnChange]）。
     * @param empty 这一列从头到尾没有读数；还没读完文件时都当作有。
     */
    fun choices(
        columns: List<RecordColumn>,
        sources: List<SourceKey> = emptyList(),
        gaps: List<RecordGap> = emptyList(),
        onChange: (SourceKey) -> Boolean = { reportsOnChange(it) },
        tools: List<ToolId?> = emptyList(),
        empty: (Int) -> Boolean = { false },
    ): List<ChartChoice> {
        val parts = columns.map { PREFIX.matchEntire(it.key) }
        fun segmentFor(index: Int): Int? {
            val field = columns[index].key
            if (!field.endsWith("angle") && !field.endsWith("speed_mps")) return null
            val key = "${field}_segment"
            return columns.indexOfFirst { it.key == key }.takeIf { it >= 0 }
        }
        if (sources.size > 1 && columns.isNotEmpty() && parts.all { it != null }) {
            return parts.withIndex().groupBy({ it.value!!.groupValues[1].toInt() }, { it.index }).mapNotNull { (source, own) ->
                val key = sources.getOrNull(source) ?: return@mapNotNull null
                val keys = own.associateBy { parts[it]!!.groupValues[2] }
                val axes = AXES.mapNotNull { keys[it] }
                val drawn = drawn(own, columns, { parts[it]!!.groupValues[2] }, empty)
                ChartChoice(
                    sourceLabel(source, key, columns, tools.getOrNull(source)), if (axes.size == 3) axes else drawn.take(1),
                    bridges = true, holds = onChange(key), gaps = gaps.filter { it.source == source },
                    segment = if (axes.size == 3) null else drawn.firstOrNull()?.let(::segmentFor),
                )
            }
        }
        val drawn = drawn(columns.indices.toList(), columns, { columns[it].key }, empty)
        val axes = AXES.mapNotNull { axis -> columns.indexOfFirst { it.key == axis }.takeIf { it >= 0 } }
        val labels = RecordDetails.optionLabels(drawn.map { columns[it] })
        val holds = sources.singleOrNull()?.let(onChange) == true
        val singles = drawn.mapIndexed { i, column ->
            val axis = if (axes.size == 3) axes.indexOf(column) else -1
            ChartChoice(ChoiceLabel.Text(if (axis >= 0) AXES[axis].uppercase(Locale.ROOT) else labels[i]), listOf(column), holds = holds, gaps = gaps, segment = segmentFor(column))
        }
        return if (axes.size == 3) listOf(ChartChoice(ChoiceLabel.All, axes, holds = holds, gaps = gaps)) + singles else singles
    }

    private fun drawn(indices: List<Int>, columns: List<RecordColumn>, key: (Int) -> String, empty: (Int) -> Boolean): List<Int> {
        val useful = indices.filter { key(it) !in NOT_DRAWN }.ifEmpty { indices }
        val measured = useful.filter { !columns[it].unit.isNullOrBlank() }.ifEmpty { useful }
        return measured.filterNot(empty).ifEmpty { measured }
    }

    /** 几列合起来的最低、最高；都没有读数时为 null。 */
    fun range(preview: RecordPreview, columns: List<Int>): Pair<Double, Double>? {
        val ranges = columns.mapNotNull { preview.range(it) }
        return if (ranges.isEmpty()) null else ranges.minOf { it.first } to ranges.maxOf { it.second }
    }

    /**
     * 最后一行在哪一刻（毫秒）：到最后一小段的中点，曲线正好画满。
     */
    fun totalMillis(preview: RecordPreview): Long =
        if (preview.usedBuckets > 0) (preview.centerSeconds(preview.usedBuckets - 1) * 1000).toLong().coerceAtLeast(1) else 1

    /**
     * 整段多长（毫秒）。「变了才报」的，最后一次变化以后不再有新的行，要画到录完（[durationMillis]）为止；
     * 没有正常结束的不知道录到什么时候，画到最后一行。
     */
    fun wholeMillis(preview: RecordPreview, choices: List<ChartChoice>, durationMillis: Long?): Long =
        maxOf(totalMillis(preview), durationMillis?.takeIf { choices.any { it.goesOn } } ?: 0)

    /** 纵轴：上下留一点；几乎一直不变的读数围着它留出范围（[RecordDetails.flatRange]），不把噪声放大。 */
    fun axis(range: Pair<Double, Double>): ChartRange.Fixed {
        RecordDetails.flatRange(range)?.let { return ChartRange.Fixed(it.first, it.second) }
        val pad = (range.second - range.first) * 0.06
        return ChartRange.Fixed((range.first - pad).toFloat(), (range.second + pad).toFloat())
    }

    /** 第 [bucket] 小段画在哪一刻（毫秒）：它的中点。 */
    private fun timeOf(preview: RecordPreview, bucket: Int): Long = (preview.centerSeconds(bucket) * 1000).toLong()

    /** 时刻不早于 [millis] 的第一小段；没有时是 [RecordPreview.usedBuckets]。 */
    private fun firstAt(preview: RecordPreview, millis: Long): Int {
        var lo = 0
        var hi = preview.usedBuckets
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (timeOf(preview, mid) < millis) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /**
     * 把 [window] 这一段装进图表缓冲，一列一条线。每一小段放最低、最高两个（同一个时刻），峰值不会被抹掉；
     * 最后来的是最低的那个时，最低的放在后面。
     * 图表的右边总是最后一个采样，所以在 [window] 的末尾补一个：两边都有数时按直线取中间的值，曲线不断在边上。
     * 之后一直没变的、断开了的，从这一小段里最后来的那个值平着画过去。
     *
     * 两指放大、拖动时每一步都要装一次，只看 [window] 里和紧挨着它的那几小段。
     */
    fun buffer(preview: RecordPreview, choice: ChartChoice, window: TimeWindow): TimeSeriesBuffer {
        val columns = IntArray(choice.columns.size) { choice.columns[it] }
        val bridges = choice.bridges
        val holds = choice.holds
        val lines = columns.size.coerceAtLeast(1)
        // 每一小段最多四个采样：前面没变时平着画的两个、最低、最高；断开的多一个空的。左右边上另外加
        val start = firstAt(preview, window.start)
        // 异常 CSV 的巨大秒数转成毫秒后会饱和到 Long.MAX_VALUE。这时右端已经包含全部小段。
        val end = if (window.end == Long.MAX_VALUE) preview.usedBuckets else firstAt(preview, window.end + 1)
        val inside = (end - start).coerceAtLeast(0)
        val segment = choice.segment
        val gaps = choice.gaps
        // 每段恰好一行的整图没有极值对和左右补点。总行数相等还不够，必须排除空段和同段多行。
        if (start == 0 && inside == preview.usedBuckets && inside > 0 && preview.rows == inside.toLong() &&
            segment == null && gaps.isEmpty() && !choice.goesOn && columns.isNotEmpty() &&
            timeOf(preview, inside - 1) == window.end && (0 until inside).all { preview.hasRows(it) }
        ) {
            return TimeSeriesBuffer(inside, lines).also { buffer ->
                buffer.replaceAll(inside, { timeOf(preview, it) }, { line, i -> preview.last(columns[line], i) })
            }
        }
        val capacity = when {
            segment != null -> inside * 6 // 缩至同一小段的两段极值之间也要断开
            choice.goesOn -> inside * (if (gaps.isEmpty()) 4 else 5)
            // 平常只放两个极值。断点一次最多加三个值。第一次命中时断点的结束时刻不晚于 t + touch，
            // 下一次还要命中，重叠就必须恰好等于 touch，此后不可能再命中。
            else -> inside * 2 + minOf(inside, gaps.size * 2) * 3
        }
        val out = Samples(capacity + 4, lines)
        val singleColumn = if (columns.size == 1 && segment == null) columns[0] else -1
        val lows = FloatArray(lines)
        val highs = FloatArray(lines)
        val lasts = FloatArray(lines)
        val nothing = FloatArray(lines) { Float.NaN }
        fun read(bucket: Int) = repeat(columns.size) { i ->
            val c = columns[i]
            lows[i] = preview.min(c, bucket).toFloat()
            highs[i] = preview.max(c, bucket).toFloat()
            lasts[i] = preview.last(c, bucket)
        }
        // 最低、最高里先放的和后放的。手指按上去只读得到同一时刻的头一个和最后一个，所以少放中间的
        fun first() = if (lasts.contentEquals(lows)) highs else lows
        fun second() = if (lasts.contentEquals(lows)) lows else highs
        // 刚装进去的是 [bucket] 的读数：从它最后来的那个值平着画到 [time]
        fun stay(bucket: Int, time: Long) {
            read(bucket)
            if (!lasts.contentEquals(second())) out.add(timeOf(preview, bucket), lasts)
            out.add(time, lasts)
        }
        // 这一列空着、只有别的数据源的行：几个数据源一起录时跳过去
        fun blank(bucket: Int) = bridges &&
            (segment == null || preview.min(segment, bucket).isNaN()) && columns.all { preview.min(it, bucket).isNaN() }

        // 缩小后几个段号可能挤在同一格。无法还原切换次序时，保留极值，避免画出并不存在的连续变化。
        fun mixed(bucket: Int) = segment != null && preview.min(segment, bucket) != preview.max(segment, bucket)
        fun changed(from: Int, to: Int) = segment != null &&
            (mixed(from) || mixed(to) || preview.max(segment, from) != preview.min(segment, to))
        // [from] 的读数之后、[to] 之前数据源断开过：从哪一刻起。读数的时刻只准到半小段，沾到一点边的不算。
        // [to] 也是读数、却还在断开的那一段里的，是断开前收到、到点才写的：接着画过去，在它后面断开
        val touch = (preview.bucketSeconds * 500).toLong().coerceAtLeast(1)
        // 每次查询的起点只会往后移。已经结束的断点不再看，下一段还没开始就停。
        // 旧文件里的顺序不一定可靠，乱序时保留原有的第一个匹配项。
        val ordered = (1 until gaps.size).all { gaps[it - 1].fromMillis <= gaps[it].fromMillis }
        var firstGap = 0
        fun cutBetween(from: Long, to: Long, reading: Boolean = true): Long? {
            while (firstGap < gaps.size && gaps[firstGap].end <= from) firstGap++
            for (i in firstGap until gaps.size) {
                val gap = gaps[i]
                if (ordered && gap.fromMillis >= to) break
                val until = gap.end
                if ((!reading || until - to <= touch) && minOf(to, until) - maxOf(from, gap.fromMillis) >= touch) {
                    return maxOf(from, gap.fromMillis)
                }
            }
            return null
        }
        // 从左边缘外面最近的一个读数开始看
        var before = start - 1
        while (before >= 0 && (!preview.hasRows(before) || blank(before))) before--
        // 上一个读数之后别的数据源有没有来过行：来过、这一列却空着，就是一直没变
        var beforeTime = if (before >= 0) timeOf(preview, before) else 0L
        var skipped = false
        for (b in before + 1 until preview.usedBuckets) {
            if (!preview.hasRows(b)) continue
            if (blank(b)) {
                skipped = true
                continue
            }
            val t = timeOf(preview, b)
            val cut = if (before >= 0 && firstGap < gaps.size) cutBetween(beforeTime, t) else null
            val hold = before >= 0 && (skipped || holds) && t - beforeTime >= HOLD_MILLIS
            skipped = false
            if (t > window.end && before < 0) break
            // 左边缘外面的那一条也放进来，线从边上进来
            if (before >= 0 && out.size == 0) {
                read(before)
                out.add(beforeTime, second())
            }
            if (before >= 0 && changed(before, b)) {
                val from = beforeTime
                out.add(minOf(window.end, from + (t - from) / 2), nothing)
                if (t > window.end) return out.toBuffer()
            } else if (t > window.end) {
                if (cut != null || hold) {
                    stay(before, minOf(cut ?: window.end, window.end))
                    if (cut != null && cut < window.end) out.add(window.end, nothing)
                } else {
                    val from = beforeTime
                    val part = (window.end - from).toFloat() / (t - from)
                    read(before)
                    val left = second().copyOf()
                    read(b)
                    val right = first()
                    out.add(window.end, FloatArray(lines) { left[it] + (right[it] - left[it]) * part })
                }
                return out.toBuffer()
            } else if (cut != null) {
                stay(before, cut)
                out.add(cut, nothing)
            } else if (hold) {
                stay(before, t - 1)
            }
            if (singleColumn >= 0) {
                // 单列没有段号，直接写标量。按位比较和 FloatArray.contentEquals 一样，区分正负零。
                val low = preview.min(singleColumn, b).toFloat()
                val high = preview.max(singleColumn, b).toFloat()
                if (low.toBits() == high.toBits()) {
                    out.add(t, low)
                } else if (preview.last(singleColumn, b).toBits() == low.toBits()) {
                    out.add(t, high)
                    out.add(t, low)
                } else {
                    out.add(t, low)
                    out.add(t, high)
                }
            } else {
                read(b)
                val highFirst = lasts.contentEquals(lows)
                out.add(t, if (highFirst) highs else lows)
                if (!lows.contentEquals(highs)) {
                    if (mixed(b)) out.add(t, nothing)
                    out.add(t, if (highFirst) lows else highs)
                }
            }
            before = b
            beforeTime = t
        }
        if (before < 0 || beforeTime >= window.end) return out.toBuffer()
        if (choice.goesOn) {
            // 后面再没有读数了，接着画平的；断了的画到断的时候为止
            val from = beforeTime
            val cut = cutBetween(from, Long.MAX_VALUE, reading = false)?.takeIf { it < window.end }
            if (out.size == 0) {
                // 最后一个读数还在窗口左边：线从那儿一直平着过来。在窗口之前就断了的，这一段里没有读数
                if (cut != null && cut <= window.start) return out.toBuffer()
                read(before)
                out.add(from, second())
            }
            stay(before, cut ?: window.end)
            if (cut != null) out.add(window.end, nothing)
        } else if (out.size > 0) {
            out.add(window.end, nothing)
        }
        return out.toBuffer()
    }

    /** 到哪一刻为止没有读数：好了以后的第一条，可能并进早它不到 [RowMixer.MIN_GAP_NANOS] 的那一行。 */
    private val RecordGap.end: Long get() = toMillis?.let { it - RowMixer.MIN_GAP_NANOS / 1_000_000 } ?: Long.MAX_VALUE

    /** 先攒在普通数组里，攒完一次交给图表：往 [TimeSeriesBuffer] 里一个个加，每加一个都要通知一遍，一段有上万个。 */
    private class Samples(capacity: Int, private val lines: Int) {
        private val times = LongArray(capacity)
        private val values = Array(lines) { FloatArray(capacity) }
        var size = 0
            private set

        fun add(time: Long, sample: FloatArray) {
            times[size] = time
            for (i in 0 until lines) values[i][size] = sample[i]
            size++
        }

        fun add(time: Long, sample: Float) {
            times[size] = time
            values[0][size] = sample
            size++
        }

        fun toBuffer(): TimeSeriesBuffer = TimeSeriesBuffer.fromColumns(times, values, size)
    }

    /** 「1:05」「1:02:03」；[stepMillis] 不到一秒时带一位小数「0:03.5」。 */
    fun clock(millis: Long, stepMillis: Long): String {
        val text = RecordFormat.duration(millis)
        return if (stepMillis >= 1_000) text else "$text.${(millis % 1000) / 100}"
    }

    /** 横轴从左到右 [count] 个时刻的字。 */
    fun ticks(window: TimeWindow, count: Int): List<String> {
        val parts = (count - 1).coerceAtLeast(1)
        val step = window.length / parts
        val extra = window.length % parts
        return List(count) { clock(window.start + step * it + extra * it / parts, step) }
    }
}

/** 横屏大图上看的那一段，毫秒，从开始录制算起。 */
data class TimeWindow(val start: Long, val end: Long) {
    val length: Long get() = end - start

    /**
     * 两指张合、拖动之后看哪一段：[focus] 是两指中间在图上的位置（0 左边、1 右边），放大时它底下的时刻不动；
     * [shift] 是手指往右拖了图宽的多少。不出 0 到 [total]，最短 [MIN_MILLIS]。
     */
    fun zoomed(total: Long, factor: Float, focus: Float, shift: Float): TimeWindow {
        val shortest = MIN_MILLIS.coerceAtMost(total)
        val size = (length / factor.coerceAtLeast(0.01f)).toLong().coerceIn(shortest, total)
        val held = start + length * focus.coerceIn(0f, 1f)
        val from = (held - size * focus.coerceIn(0f, 1f) - size * shift).toLong().coerceIn(0, total - size)
        return TimeWindow(from, from + size)
    }

    companion object {
        const val MIN_MILLIS = 500L
    }
}
