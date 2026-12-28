package dev.toolbox.feature.records

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordFormat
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
}

/**
 * 详情页曲线上面的一个选项：画哪几列。
 *
 * @property columns 列的下标；三条时是 X / Y / Z。
 * @property bridges 空格子不算断：几个数据源一起录时，别的数据源来了一行，这一列本来就是空的。
 *   一个数据源的记录里空格子是真的没有读数，曲线断开。
 * @property holds 「变了才报」的数据源单独录的：隔很久才来下一行，中间是没变。
 */
data class ChartChoice(val label: ChoiceLabel, val columns: List<Int>, val bridges: Boolean = false, val holds: Boolean = false)

/** 整段曲线怎么画：有哪些选项、放大到哪一段、时间怎么写。纯计算，单元测试覆盖。 */
object RecordChart {

    /** 几个数据源一起录的，各列的标识前面加「s序号_」。 */
    fun prefixed(source: Int, column: RecordColumn): RecordColumn = column.copy(key = "s${source}_${column.key}")

    private val PREFIX = Regex("s(\\d+)_(.+)")
    private val AXES = listOf("x", "y", "z")

    /** 说明一条读数可不可信、有多长的列：在 CSV 里有用，画成曲线没有意思。 */
    private val NOT_DRAWN = setOf("accuracy", "array_length")

    /** 变了才报的数据源。 */
    private val ON_CHANGE = setOf(DataSourceId.LIGHT.key, DataSourceId.PROXIMITY.key)

    /** 隔了这么久没有新读数才当作一直没变、画成平的，再短的直接连过去。 */
    private const val HOLD_MILLIS = 1_000L

    /**
     * 有 X / Y / Z 的第一个是「全部」，后面一列一个；几个数据源一起录的一个数据源一个。
     * 编码、开关一类没有单位的列，只有在全都没有单位时才列出来。
     *
     * @param sources 记录来自哪几个数据源（[RecordOrigin.Source.keys]）。
     * @param empty 这一列从头到尾没有读数；还没读完文件时都当作有。
     */
    fun choices(columns: List<RecordColumn>, sources: List<SourceKey> = emptyList(), empty: (Int) -> Boolean = { false }): List<ChartChoice> {
        val parts = columns.map { PREFIX.matchEntire(it.key) }
        if (sources.size > 1 && columns.isNotEmpty() && parts.all { it != null }) {
            return parts.withIndex().groupBy({ it.value!!.groupValues[1].toInt() }, { it.index }).mapNotNull { (source, own) ->
                val key = sources.getOrNull(source) ?: return@mapNotNull null
                val keys = own.associateBy { parts[it]!!.groupValues[2] }
                val axes = AXES.mapNotNull { keys[it] }
                val drawn = drawn(own, columns, { parts[it]!!.groupValues[2] }, empty)
                // 厂商私有的传感器从键里只看得出系统给的英文名；列名开头写着录的时候用的中文名
                val label = if (key is SourceKey.Sensor) ChoiceLabel.Text(columns[own.first()].label.substringBefore(' ')) else ChoiceLabel.Source(key)
                ChartChoice(label, if (axes.size == 3) axes else drawn.take(1), bridges = true)
            }
        }
        val drawn = drawn(columns.indices.toList(), columns, { columns[it].key }, empty)
        val axes = AXES.mapNotNull { axis -> columns.indexOfFirst { it.key == axis }.takeIf { it >= 0 } }
        val labels = RecordDetails.optionLabels(drawn.map { columns[it] })
        val holds = sources.singleOrNull() in ON_CHANGE
        val singles = drawn.mapIndexed { i, column ->
            val axis = if (axes.size == 3) axes.indexOf(column) else -1
            ChartChoice(ChoiceLabel.Text(if (axis >= 0) AXES[axis].uppercase(Locale.ROOT) else labels[i]), listOf(column), holds = holds)
        }
        return if (axes.size == 3) listOf(ChartChoice(ChoiceLabel.All, axes)) + singles else singles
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
     * 整段多长（毫秒）：到最后一小段的中点，曲线正好画满。
     */
    fun totalMillis(preview: RecordPreview): Long =
        if (preview.usedBuckets > 0) (preview.centerSeconds(preview.usedBuckets - 1) * 1000).toLong().coerceAtLeast(1) else 1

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
     * 把 [window] 这一段装进图表缓冲，一列一条线。每一小段先放最低、再放最高（同一个时刻），峰值不会被抹掉。
     * 图表的右边总是最后一个采样，所以在 [window] 的末尾补一个：两边都有数时按直线取中间的值，曲线不断在边上。
     *
     * 两指放大、拖动时每一步都要装一次，只看 [window] 里和紧挨着它的那几小段。
     */
    fun buffer(preview: RecordPreview, choice: ChartChoice, window: TimeWindow): TimeSeriesBuffer {
        val columns = choice.columns
        val lines = columns.size.coerceAtLeast(1)
        // 每一小段最多三个采样：没变时停在原来的值上的、最低、最高。左右边上各多一个
        val inside = (firstAt(preview, window.end + 1) - firstAt(preview, window.start)).coerceAtLeast(0)
        val out = Samples(inside * 3 + 3, lines)
        val lows = FloatArray(lines)
        val highs = FloatArray(lines)
        fun read(bucket: Int) = columns.forEachIndexed { i, c ->
            lows[i] = preview.min(c, bucket).toFloat()
            highs[i] = preview.max(c, bucket).toFloat()
        }
        // 这一列空着、只有别的数据源的行：几个数据源一起录时跳过去
        fun blank(bucket: Int) = choice.bridges && columns.all { preview.min(it, bucket).isNaN() }
        // 从左边缘外面最近的一个读数开始看
        var before = firstAt(preview, window.start) - 1
        while (before >= 0 && (!preview.hasRows(before) || blank(before))) before--
        // 上一个读数之后别的数据源有没有来过行：来过、这一列却空着，就是一直没变
        var skipped = false
        for (b in before + 1 until preview.usedBuckets) {
            if (!preview.hasRows(b)) continue
            if (blank(b)) {
                skipped = true
                continue
            }
            val t = timeOf(preview, b)
            val hold = before >= 0 && (skipped || choice.holds) && t - timeOf(preview, before) >= HOLD_MILLIS
            skipped = false
            if (t > window.end) {
                if (before >= 0) {
                    val from = timeOf(preview, before)
                    val part = (window.end - from).toFloat() / (t - from)
                    read(before)
                    val left = highs.copyOf()
                    read(b)
                    if (out.size == 0) out.add(from, left)
                    out.add(window.end, FloatArray(lines) { if (hold) left[it] else left[it] + (lows[it] - left[it]) * part })
                    return out.toBuffer()
                }
                break
            }
            // 左边缘外面的那一条也放进来，线从边上进来
            if (before >= 0 && out.size == 0) {
                read(before)
                out.add(timeOf(preview, before), highs)
            }
            if (hold) {
                read(before)
                out.add(t - 1, highs)
            }
            read(b)
            out.add(t, lows)
            if (!lows.contentEquals(highs)) out.add(t, highs)
            before = b
        }
        val last = out.size - 1
        if (last >= 0 && out.timeAt(last) < window.end) {
            // 几个数据源一起录时，后面没有新读数是没变（光线）或者正好轮到别的数据源：接着画到头
            out.add(window.end, FloatArray(lines) { if (choice.bridges || choice.holds) out.valueAt(it, last) else Float.NaN })
        }
        return out.toBuffer()
    }

    /** 先攒在普通数组里，攒完一次交给图表：往 [TimeSeriesBuffer] 里一个个加，每加一个都要通知一遍，一段有上万个。 */
    private class Samples(capacity: Int, private val lines: Int) {
        private val times = LongArray(capacity)
        private val values = FloatArray(capacity * lines)
        var size = 0
            private set

        fun add(time: Long, sample: FloatArray) {
            times[size] = time
            sample.copyInto(values, size * lines)
            size++
        }

        fun timeAt(index: Int): Long = times[index]

        fun valueAt(line: Int, index: Int): Float = values[index * lines + line]

        fun toBuffer(): TimeSeriesBuffer = TimeSeriesBuffer(size.coerceAtLeast(1), lines).also { buffer ->
            buffer.replaceAll(size, { times[it] }, { line, i -> valueAt(line, i) })
        }
    }

    /** 「1:05」「1:02:03」；[stepMillis] 不到一秒时带一位小数「0:03.5」。 */
    fun clock(millis: Long, stepMillis: Long): String {
        val text = RecordFormat.duration(millis)
        return if (stepMillis >= 1_000) text else "$text.${(millis % 1000) / 100}"
    }

    /** 横轴从左到右 [count] 个时刻的字。 */
    fun ticks(window: TimeWindow, count: Int): List<String> {
        val step = window.length / (count - 1).coerceAtLeast(1)
        return List(count) { clock(window.start + window.length * it / (count - 1), step) }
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
