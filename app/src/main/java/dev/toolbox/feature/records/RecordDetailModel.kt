package dev.toolbox.feature.records

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.core.record.RecordMeta
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordStopReason
import dev.toolbox.core.record.RecordTime
import dev.toolbox.core.record.durationMillis
import dev.toolbox.core.record.status
import dev.toolbox.core.record.totalBytes
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

/** 详情页里「结束原因」那一格写什么；用户正常停止时没有这一格。 */
enum class EndReason { RECORDING, ROW_LIMIT, SIZE_LIMIT, BUFFER_LIMIT, ATTACHMENT_LIMIT, INTERRUPTED, WRITE_ERROR }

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
 * @property canExport 可以分享、保存、删除、看曲线：不在录制中。没正常结束的也可以（已经写下的完整行都在）。
 * @property toolOpenable 对应的工具做好了，可以「打开工具」。
 * @property sourceOpenable 数据源录的记录，这台手机上有这个数据源，可以「打开〈数据源名〉」。
 * @property sizeText CSV 和附件加起来的大小（记录占的空间）。
 * @property attachment 附件；没有为 null。
 * @property csvSizeText 有附件时单独写 CSV 的大小；没有附件时为 null（[sizeText] 就是 CSV 的）。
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
    val rowsText: String,
    val sizeText: String,
    val endReason: EndReason?,
    val columns: List<RecordColumn>,
    val canExport: Boolean,
    val toolOpenable: Boolean,
    val sourceOpenable: Boolean = false,
    val attachment: AttachmentInfo? = null,
    val csvSizeText: String? = null,
)

object RecordDetails {

    /** @param sourceAvailable 这台手机上有没有这个数据源（[RecordOrigins.sourceAvailable]）；预览、测试里默认没有。 */
    fun of(
        meta: RecordMeta,
        nowMillis: Long,
        zone: ZoneId,
        sourceAvailable: (SourceKey) -> Boolean = { false },
    ): RecordDetail {
        val status = meta.status
        val origin = RecordOrigins.of(meta)
        return RecordDetail(
            id = meta.id,
            title = meta.title,
            tool = meta.tool,
            origin = origin,
            category = RecordOrigins.category(origin),
            status = status,
            startTime = RecordTime.of(meta.startedAtEpochMillis, nowMillis, zone),
            durationText = when (status) {
                RecordStatus.RECORDING -> RecordFormat.duration(nowMillis - meta.startedAtEpochMillis)
                else -> meta.durationMillis?.let(RecordFormat::duration)
            },
            rowsText = RecordFormat.rows(meta.rowCount),
            sizeText = RecordFormat.bytes(meta.totalBytes),
            endReason = endReason(meta),
            columns = meta.columns,
            canExport = status != RecordStatus.RECORDING,
            toolOpenable = meta.tool?.let { ToolCatalog[it].implemented } == true,
            sourceOpenable = (origin as? RecordOrigin.Source)?.key?.let(sourceAvailable) == true,
            attachment = meta.attachment?.let {
                AttachmentInfo(it.kind, it.displayName, it.extension, RecordFormat.bytes(it.bytes))
            },
            csvSizeText = meta.attachment?.let { RecordFormat.bytes(meta.fileBytes) },
        )
    }

    fun endReason(meta: RecordMeta): EndReason? = when (meta.status) {
        RecordStatus.RECORDING -> EndReason.RECORDING
        RecordStatus.INTERRUPTED -> EndReason.INTERRUPTED
        RecordStatus.WRITE_FAILED -> EndReason.WRITE_ERROR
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
     * 切换看哪一列的那排选项上写的字：列名去掉第一个括号起的说明
     * （「服务状态（1 在服务中，0 无服务…）」→「服务状态」），完整的列名写在选项下面和「各列」卡里。
     * 去掉以后有空的或者重名的（分不清是哪一列）就都用完整的列名。
     */
    fun optionLabels(columns: List<RecordColumn>): List<String> {
        val short = columns.map { c -> c.label.substringBefore('（').substringBefore('(').trim() }
        return if (short.any { it.isEmpty() } || short.toSet().size != short.size) columns.map { it.label } else short
    }

    /** 列数不超过这个数时用一排等宽的格子（字可以折行），再多就用按文字宽度、可以横向滚动的那种。 */
    const val MAX_EQUAL_OPTIONS = 3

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
        val text = when {
            a >= 1000 -> String.format(Locale.ROOT, "%.0f", v)
            a >= 10 -> String.format(Locale.ROOT, "%.1f", v)
            a >= 1 -> String.format(Locale.ROOT, "%.2f", v)
            else -> String.format(Locale.ROOT, "%.3g", v)
        }
        return text.replace('-', '−')
    }
}
