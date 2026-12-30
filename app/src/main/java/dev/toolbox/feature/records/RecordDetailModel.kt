package dev.toolbox.feature.records

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.fixed
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.core.record.RecordGap
import dev.toolbox.core.record.RecordMeta
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordStopReason
import dev.toolbox.core.record.SourceKeys
import dev.toolbox.core.record.RecordTime
import dev.toolbox.core.record.RecordTitles
import dev.toolbox.core.record.durationMillis
import dev.toolbox.core.record.status
import dev.toolbox.core.record.totalBytes
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

/** 详情页里「结束原因」那一格写什么；用户正常停止时没有这一格。[NO_READINGS] 是数据源一个也没打开过就停了。 */
enum class EndReason { RECORDING, ROW_LIMIT, SIZE_LIMIT, BUFFER_LIMIT, ATTACHMENT_LIMIT, SOURCE_LOST, NO_READINGS, INTERRUPTED, WRITE_ERROR, FILE_CHANGED }

/**
 * 记录的附件（例如 GNSS 页的 RINEX 观测文件）：详情页单独一张卡，可以分享、保存。
 *
 * @property kind 附件种类（`rinex_obs`），列表页按它打标签。
 * @property name 给人看的名字（「RINEX 3.05 观测文件」）。
 * @property extension 文件后缀，不带点（`obs`）。
 * @property sizeText 附件大小。
 */
data class AttachmentInfo(
    val kind: String,
    val name: String,
    val extension: String,
    val sizeText: String,
)

/**
 * 详情页要显示的东西（纯数据，[RecordDetails.of] 生成）。
 *
 * @property durationText 录完的时长；没正常结束（不知道结束时间）时为 null，页面改用曲线读出来的「数据跨度」。
 * @property durationMillis 同上，毫秒；还在录的也是 null。
 * @property canExport 可以分享、保存、删除、看曲线：不在录制中。没正常结束的也可以（已经写下的完整行都在）。
 * @property toolOpenable 对应的工具做好了，可以「打开工具」。
 * @property sourceOpenable 数据源录的记录，这台手机上有这个数据源，可以「打开〈数据源名〉」。
 * @property sizeText CSV 和附件加起来的大小（记录占的空间）。
 * @property attachment 附件；没有为 null。
 * @property csvSizeText 有附件时单独写 CSV 的大小；没有附件时为 null（[sizeText] 就是 CSV 的）。
 * @property onChange 变了才报的数据源：隔很久没有新读数就是没变，曲线画平。
 * @property gaps 录制中断开过的几段，曲线在这里断开。
 * @property broken 哪几个数据源中断过，标题卡上写一句。
 * @property lost 正在录、现在断着的那几个，隔一阵重开一次；写另外一句，不算在 [broken] 里。
 * @property sources 读数来自哪几个数据源；工具录的也有。
 * @property tools 和 [sources] 一一对应：录的是哪个工具的读数，直接录数据源的为 null。
 */
data class RecordDetail(
    val id: String,
    val title: String,
    val tool: ToolId?,
    val origin: RecordOrigin,
    val category: Category?,
    val status: RecordStatus,
    val startTime: RecordTime,
    val durationText: String?,
    val durationMillis: Long? = null,
    val rowsText: String,
    val sizeText: String,
    val endReason: EndReason?,
    val columns: List<RecordColumn>,
    val canExport: Boolean,
    val toolOpenable: Boolean,
    val sourceOpenable: Boolean = false,
    val attachment: AttachmentInfo? = null,
    val csvSizeText: String? = null,
    val onChange: Set<SourceKey> = emptySet(),
    val gaps: List<RecordGap> = emptyList(),
    val broken: List<ChoiceLabel> = emptyList(),
    val lost: List<ChoiceLabel> = emptyList(),
    val sources: List<SourceKey> = emptyList(),
    val tools: List<ToolId?> = emptyList(),
    val customTitle: Boolean = false,
) {
    /** 标题卡上写的名字：开始时间在下一行，默认标题里的时间不重复写。 */
    val name: String get() = if (customTitle) title else RecordTitles.withoutTime(title)
}

object RecordDetails {

    /**
     * @param reportsOnChange 是不是变了才报的数据源（[RecordChart.reportsOnChange]）。
     * @param sourceAvailable 这台手机上有没有这个数据源（[RecordOrigins.sourceAvailable]）；预览、测试里默认没有。
     */
    fun of(
        meta: RecordMeta,
        nowMillis: Long,
        zone: ZoneId,
        reportsOnChange: (SourceKey) -> Boolean = { RecordChart.reportsOnChange(it) },
        sourceAvailable: (SourceKey) -> Boolean = { false },
    ): RecordDetail {
        val status = meta.status
        val origin = RecordOrigins.of(meta)
        val sources = SourceKeys.decode(meta.sourceKey)
        val tools = if (meta.tool != null) listOf(meta.tool) else SourceKeys.tools(meta.sourceKey)
        val lost = if (status == RecordStatus.RECORDING) meta.gaps.filter { it.toMillis == null }.map { it.source }.toSet() else emptySet()
        fun labels(which: Collection<Int>) = which.distinct().sorted().mapNotNull { i ->
            sources.getOrNull(i)?.let { RecordChart.sourceLabel(i, it, meta.columns, tools.getOrNull(i)) }
        }
        return RecordDetail(
            id = meta.id,
            title = meta.title,
            customTitle = meta.customTitle,
            tool = meta.tool,
            origin = origin,
            category = RecordOrigins.category(origin),
            status = status,
            startTime = RecordTime.of(meta.startedAtEpochMillis, nowMillis, zone),
            durationText = when (status) {
                RecordStatus.RECORDING -> RecordFormat.duration(nowMillis - meta.startedAtEpochMillis)
                else -> meta.durationMillis?.let(RecordFormat::duration)
            },
            durationMillis = meta.durationMillis,
            rowsText = RecordFormat.rows(meta.rowCount),
            sizeText = RecordFormat.bytes(meta.totalBytes),
            endReason = endReason(meta),
            columns = meta.columns,
            canExport = status != RecordStatus.RECORDING,
            toolOpenable = meta.tool?.let { ToolCatalog[it].implemented } == true,
            sourceOpenable = (origin as? RecordOrigin.Source)?.takeIf { it.others.isEmpty() }?.key?.let(sourceAvailable) == true,
            attachment = meta.attachment?.let {
                AttachmentInfo(it.kind, it.displayName, it.extension, RecordFormat.bytes(it.bytes))
            },
            csvSizeText = meta.attachment?.let { RecordFormat.bytes(meta.fileBytes) },
            onChange = sources.filter(reportsOnChange).toSet(),
            gaps = meta.gaps,
            broken = labels(brokenSources(meta, alone = sources.size == 1) - lost),
            lost = labels(lost),
            sources = sources,
            tools = tools,
        )
    }

    /** 中断过的是第几个。只录一个、断了就停下来的，停的原因已经写明；一个读数都没有的，从来没打开过，不叫中断。 */
    private fun brokenSources(meta: RecordMeta, alone: Boolean): Set<Int> = when {
        endReason(meta) == EndReason.NO_READINGS -> emptySet()
        endReason(meta) == EndReason.SOURCE_LOST && alone -> meta.gaps.filter { it.toMillis != null }.map { it.source }.toSet()
        else -> meta.gaps.map { it.source }.toSet()
    }

    fun endReason(meta: RecordMeta): EndReason? = when (meta.status) {
        RecordStatus.RECORDING -> EndReason.RECORDING
        RecordStatus.INTERRUPTED -> EndReason.INTERRUPTED
        RecordStatus.FILE_CHANGED -> EndReason.FILE_CHANGED
        RecordStatus.WRITE_FAILED -> EndReason.WRITE_ERROR
        RecordStatus.SOURCE_LOST -> if (meta.rowCount == 0L) EndReason.NO_READINGS else EndReason.SOURCE_LOST
        RecordStatus.LIMITED -> when (meta.stopReason) {
            RecordStopReason.ROW_LIMIT -> EndReason.ROW_LIMIT
            RecordStopReason.SIZE_LIMIT -> EndReason.SIZE_LIMIT
            RecordStopReason.ATTACHMENT_LIMIT -> EndReason.ATTACHMENT_LIMIT
            else -> EndReason.BUFFER_LIMIT
        }
        RecordStatus.COMPLETE -> null
    }

    /** 改名：去掉首尾空白，空的不算；最多 [MAX_TITLE] 个字符（按码点算，不切断表情）。 */
    fun cleanTitle(input: String): String? {
        val trimmed = input.replace(Regex("[\\r\\n\\t]+"), " ").trim()
        if (trimmed.isEmpty()) return null
        val points = trimmed.codePoints().limit(MAX_TITLE.toLong()).toArray()
        return String(points, 0, points.size)
    }

    const val MAX_TITLE = 60

    /**
     * 标题显示用：空格隔开的每一段（「海拔与气压趋势」「12月4日」「02:04」）里每两个字之间插一个
     * 不换行连接符（U+2060 WORD JOINER），换行只落在空格上，不会把「趋势」拆成「趋 / 势」。
     * 中文没有词间空格，系统的按词断行（`LineBreak.Heading` 的 Phrase）对中文不起作用，所以要自己连起来。
     * 超过 [MAX_JOINED_SEGMENT] 个字的段（用户改的长标题、没有空格）不连：一段比一行还宽时只能在段里断开。
     * 这种段在「.」后面插一个零宽空格（U+200B）：「qti.sensor.amd_lite」放不下时断成「qti.sensor.」/「amd_lite」，
     * 不会只甩出最后一个字母。点隔开的每一部分（没有「.」时就是整段）自己也超过 [MAX_JOINED_SEGMENT] 个字时，
     * 这一部分的「_」后面也插：「binned_brightness」一行放不下时断成「binned_」/「brightness」。
     * 几个数据源一起录的名字（「加速度计、光线」）可以在顿号后面断。
     * 短的部分不在「_」后面断：标题是平均分行，会挑最均匀的断点，一行放得下整个名字时也会拆成
     * 「qti.sensor.amd_ / lite 12月2日」。只用来画，改名框、分享文件名用原来的标题。
     */
    fun keepWordsTogether(title: String): String {
        if (title.isEmpty()) return title
        return title.split(' ').joinToString(" ") { word -> word.split('、').joinToString("、") { keepTogether(it) } }
    }

    private fun keepTogether(segment: String): String =
        if (segment.codePointCount(0, segment.length) > MAX_JOINED_SEGMENT) {
            segment.split('.').joinToString(".\u200B") { part ->
                if (part.codePointCount(0, part.length) > MAX_JOINED_SEGMENT) part.replace("_", "_\u200B") else part
            }
        } else {
            joinCharacters(segment)
        }

    /** 每两个字（按码点，不切断表情）之间插一个 [WORD_JOINER]。 */
    private fun joinCharacters(segment: String): String {
        val points = segment.codePoints().toArray()
        if (points.size < 2) return segment
        return buildString {
            points.forEachIndexed { i, cp ->
                if (i > 0) append(WORD_JOINER)
                appendCodePoint(cp)
            }
        }
    }

    /**
     * 「打开〈名称〉」：名称以拉丁字母或数字开头时中间留一个空格（「打开 G 值仪表」「打开 Wi-Fi」），
     * 中文开头的不留（「打开声级计」），和全应用中西文之间留空格的写法一致。
     */
    fun openLabelNeedsSpace(name: String): Boolean {
        val c = name.firstOrNull() ?: return false
        return c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9'
    }

    /**
     * 整串不拆到两行：空格隔开的每一段里每两个字之间插 [WORD_JOINER]，段与段之间换成不换行空格。
     * 「昨天」「11月30日」「14:20」「963 B」都不会被拆开（「昨天」是汉字，光换空格挡不住「昨 / 天」）。
     * [breakBetweenParts] 为 true 时段与段之间留普通空格，只能在那里断开（整串比一行还长时用）。
     */
    fun noBreak(text: String, breakBetweenParts: Boolean = false): String =
        text.split(' ').joinToString(if (breakBetweenParts) " " else "\u00A0") { joinCharacters(it) }

    /** [axisNumber] 从这里起用指数写法。 */
    private const val SCIENTIFIC_ABOVE = 1e7
    private const val SCIENTIFIC_BELOW = 1e-4

    /** 不换行连接符。 */
    const val WORD_JOINER = '\u2060'

    /** 连成一体的段最多几个字：再长就可能比一行宽（大字体、窄屏上一行约 8–10 个汉字）。 */
    const val MAX_JOINED_SEGMENT = 10

    /**
     * 切换看哪一列的那排选项上写的字：列名去掉第一个括号起的说明
     * （「服务状态（1 在服务中，0 无服务…）」→「服务状态」），完整的列名写在选项下面和「各列」卡里。
     * 去掉以后有空的或者重名的（分不清是哪一列）就都用完整的列名。
     */
    fun optionLabels(columns: List<RecordColumn>): List<String> {
        val short = columns.map { c -> c.label.substringBefore('（').substringBefore('(').trim() }
        val labels = if (short.any { it.isEmpty() } || short.toSet().size != short.size) columns.map { it.label } else short
        return withoutCommonPrefix(labels)
    }

    /**
     * 各列都以同一个词开头时（数据源页录的列都带传感器名：「光线传感器 照度」「光线传感器 系统报告的精度」）
     * 选项上去掉这个词，只留「照度」「系统报告的精度」：选项短了，两列时也不会一格一行、一格两行。
     * 只去到最后一个公共空格为止，不切断词；去掉以后有空的就不去。完整的列名写在选项下面。
     * 有一列的名字正好就是这个词时（「相对湿度」和「相对湿度 系统报告的精度」），那一列留着全名，其余的去掉它。
     */
    private fun withoutCommonPrefix(labels: List<String>): List<String> {
        if (labels.size < 2) return labels
        var common = labels[0].length
        for (l in labels) {
            var i = 0
            while (i < common && i < l.length && l[i] == labels[0][i]) i++
            common = i
        }
        val whole = labels.all { it.length == common || it[common] == ' ' }
        val cut = if (whole) common else labels[0].lastIndexOf(' ', common - 1) + 1
        if (cut <= 0) return labels
        val stripped = labels.map { if (it.length == cut) it else it.substring(cut).trim() }
        return if (stripped.any { it.isEmpty() } || stripped.toSet().size != stripped.size) labels else stripped
    }

    /**
     * 整段几乎是一条平线（例如校准偏移一直是 0）时自适应纵轴会放大到 ±1e-7 那样的刻度：
     * 改成以它为中心、上下各留 1 个单位（或数值的 10%）的固定范围。不是平线时返回 null。
     */
    fun flatRange(range: Pair<Double, Double>): Pair<Float, Float>? {
        val (lo, hi) = range
        val center = (lo + hi) / 2
        val pad = maxOf(1.0, abs(center) * 0.1)
        if (hi - lo >= pad * 1e-3) return null
        return (center - pad).toFloat() to (center + pad).toFloat()
    }

    /**
     * 图例、纵轴上的数：三位有效数字左右，负号用「−」。「74.9」「1013」「0.0210」「−3.20」。
     */
    fun axisNumber(v: Double): String {
        val a = abs(v)
        if (a == 0.0) return "0"
        if (!a.isFinite()) return "—"
        // 特别大、特别小的（模拟器的环境温度报 −1e30）用「−1.00e30」，和数据源页一样；
        // 照常写会是三十几位的数字，图例折成两行、纵轴的字挤满一行
        if (a >= SCIENTIFIC_ABOVE || a < SCIENTIFIC_BELOW) {
            var exp = kotlin.math.floor(kotlin.math.log10(a)).toInt()
            var mantissa = v / 10.0.pow(exp)
            if (abs(fixed(mantissa, 2).toDouble()) >= 10.0) {
                mantissa /= 10.0
                exp += 1
            }
            return (fixed(mantissa, 2) + "e" + exp).replace('-', '−')
        }
        val text = when {
            a >= 99.95 -> fixed(v, 0)
            a >= 10 -> fixed(v, 1)
            a >= 1 -> fixed(v, 2)
            else -> String.format(Locale.ROOT, "%.3g", v)
        }
        return text.replace('-', '−')
    }
}
