package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellRat
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * 导出收集簿的 CSV（纯函数，有单元测试）。和记录的 CSV 同一套规矩：UTF-8 带 BOM、CRLF、`Locale.ROOT`、
 * 非有限值留空；文字里有逗号、引号、换行时整格加引号（引号写两遍）。
 * 时间是带时区偏移的 ISO-8601；经纬度是小区的代表位置（信号最强的那个点）。
 */
internal object CellLogCsv {

    const val EXTENSION = "csv"
    const val MIME_TYPE = "text/csv"

    val COLUMNS = listOf(
        "rat", "mcc", "mnc", "cell_id", "enb", "sector", "area_code", "pci", "channel", "band", "operator",
        "served", "first_seen", "last_seen", "visits", "best_dbm", "lat", "lon",
    )

    private val TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    fun write(out: Appendable, cells: List<LoggedCell>, zone: ZoneId) {
        out.append('\uFEFF')
        out.append(COLUMNS.joinToString(",")).append("\r\n")
        for (cell in cells) {
            val site = if (cell.rat == CellRat.LTE) lteSite(cell.cellId) else null
            val where = CellLogGeo.representative(cell.points)
            val fields = listOf(
                cell.rat.name,
                cell.mcc,
                cell.mnc,
                cell.cellId.toString(),
                site?.first?.toString().orEmpty(),
                site?.second?.toString().orEmpty(),
                cell.areaCode?.toString().orEmpty(),
                cell.pci?.toString().orEmpty(),
                cell.channel?.toString().orEmpty(),
                cell.band.orEmpty(),
                cell.operator.orEmpty(),
                if (cell.served) "1" else "0",
                time(cell.firstSeenMillis, zone),
                time(cell.lastSeenMillis, zone),
                cell.visits.toString(),
                cell.bestDbm?.toString().orEmpty(),
                degrees(where?.lat),
                degrees(where?.lon),
            )
            out.append(fields.joinToString(",") { quote(it) }).append("\r\n")
        }
    }

    fun text(cells: List<LoggedCell>, zone: ZoneId): String = StringBuilder().also { write(it, cells, zone) }.toString()

    private fun time(millis: Long, zone: ZoneId): String =
        TIME.format(OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), zone).truncatedTo(ChronoUnit.SECONDS))

    private fun degrees(value: Double?): String =
        value?.takeIf { it.isFinite() }?.let { String.format(Locale.ROOT, "%.5f", it) }.orEmpty()

    private fun quote(text: String): String =
        if (text.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) "\"" + text.replace("\"", "\"\"") + "\"" else text
}
