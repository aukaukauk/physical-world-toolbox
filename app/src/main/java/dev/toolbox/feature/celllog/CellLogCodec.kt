package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellRat
import java.util.Locale

/** 读收集簿的结果。 */
internal sealed interface LoadResult {
    /** 读到了（文件不存在时是空簿）。[badLines] 是跳过的坏行数。 */
    data class Loaded(val book: CellLogBook, val badLines: Int = 0) : LoadResult

    /** 文件是更新的版本写的，这一版读不了。 */
    data object TooNew : LoadResult

    /** 文件在，但读不出来（不是收集簿的格式、读盘出错）。 */
    data object Unreadable : LoadResult
}

/**
 * 收集簿的文本格式（纯函数，有单元测试）。UTF-8，第一行「celllog⇥版本号」，之后每行一个小区，
 * 制表符分隔 15 列：制式、mcc、mnc、小区号、TAC / LAC、PCI、信道号、频段、运营商名、当过服务小区（1 / 0）、
 * 首次见到、最近见到、来过几次、最强信号、记录点。空值写空串；记录点是若干「纬度,经度,精度,信号,TA,时间」用「;」连起来，
 * 经纬度五位小数（约 1 m）。
 */
internal object CellLogCodec {

    const val MAGIC = "celllog"
    const val VERSION = 1

    private const val COLUMNS = 15

    fun encode(book: CellLogBook): String = buildString {
        append(MAGIC).append('\t').append(VERSION).append('\n')
        for (cell in book.cells.values) {
            val fields = listOf(
                cell.rat.name,
                cell.mcc,
                cell.mnc,
                cell.cellId.toString(),
                cell.areaCode.orEmpty(),
                cell.pci.orEmpty(),
                cell.channel.orEmpty(),
                cell.band?.let(::clean).orEmpty(),
                cell.operator?.let(::clean).orEmpty(),
                if (cell.served) "1" else "0",
                cell.firstSeenMillis.toString(),
                cell.lastSeenMillis.toString(),
                cell.visits.toString(),
                cell.bestDbm.orEmpty(),
                cell.points.joinToString(";") { p ->
                    listOf(
                        String.format(Locale.ROOT, "%.5f", p.lat),
                        String.format(Locale.ROOT, "%.5f", p.lon),
                        p.accuracyM.orEmpty(),
                        p.dbm.orEmpty(),
                        p.ta.orEmpty(),
                        p.timeMillis.toString(),
                    ).joinToString(",")
                },
            )
            fields.joinTo(this, "\t")
            append('\n')
        }
    }

    fun decode(text: String): LoadResult {
        if (text.isEmpty()) return LoadResult.Loaded(CellLogBook())
        val lines = text.split('\n').map { it.removeSuffix("\r") }
        val header = lines.first().split('\t')
        if (header.size != 2 || header[0] != MAGIC) return LoadResult.Unreadable
        val version = header[1].toIntOrNull() ?: return LoadResult.Unreadable
        if (version > VERSION) return LoadResult.TooNew
        if (version < 1) return LoadResult.Unreadable
        val cells = LinkedHashMap<String, LoggedCell>()
        var bad = 0
        for (line in lines.drop(1)) {
            if (line.isEmpty()) continue
            val cell = parseLine(line)
            if (cell == null) {
                bad++
            } else {
                cells[cell.key] = cell
            }
        }
        return LoadResult.Loaded(CellLogBook(cells), bad)
    }

    private fun parseLine(line: String): LoggedCell? {
        val f = line.split('\t')
        if (f.size != COLUMNS) return null
        val rat = CellRat.entries.firstOrNull { it.name == f[0] } ?: return null
        val mcc = f[1].takeIf { it.isNotEmpty() } ?: return null
        val mnc = f[2].takeIf { it.isNotEmpty() } ?: return null
        val cellId = f[3].toLongOrNull() ?: return null
        val areaCode = optInt(f[4]) ?: return null
        logKey(rat, mcc, mnc, cellId, areaCode.value) ?: return null
        val served = when (f[9]) {
            "1" -> true
            "0" -> false
            else -> return null
        }
        val points = if (f[14].isEmpty()) {
            emptyList()
        } else {
            f[14].split(';').map { parsePoint(it) ?: return null }
        }
        return LoggedCell(
            rat = rat,
            mcc = mcc,
            mnc = mnc,
            cellId = cellId,
            areaCode = areaCode.value,
            pci = (optInt(f[5]) ?: return null).value,
            channel = (optInt(f[6]) ?: return null).value,
            band = f[7].takeIf { it.isNotEmpty() },
            operator = f[8].takeIf { it.isNotEmpty() },
            served = served,
            firstSeenMillis = f[10].toLongOrNull() ?: return null,
            lastSeenMillis = f[11].toLongOrNull() ?: return null,
            visits = f[12].toIntOrNull()?.takeIf { it >= 1 } ?: return null,
            bestDbm = (optInt(f[13]) ?: return null).value,
            points = points,
        )
    }

    private fun parsePoint(text: String): CellPoint? {
        val f = text.split(',')
        if (f.size != 6) return null
        val lat = f[0].toDoubleOrNull()?.takeIf { it.isFinite() && it in -90.0..90.0 } ?: return null
        val lon = f[1].toDoubleOrNull()?.takeIf { it.isFinite() && it in -180.0..180.0 } ?: return null
        return CellPoint(
            lat = lat,
            lon = lon,
            accuracyM = (optInt(f[2]) ?: return null).value,
            dbm = (optInt(f[3]) ?: return null).value,
            ta = (optInt(f[4]) ?: return null).value,
            timeMillis = f[5].toLongOrNull() ?: return null,
        )
    }

    /** 可空的整数列：空串是 null 值；不是整数时整个结果为 null（坏行）。 */
    private class Opt(val value: Int?)

    private fun optInt(text: String): Opt? = if (text.isEmpty()) Opt(null) else text.toIntOrNull()?.let { Opt(it) }

    /** 名字里的制表符、换行、分号会弄坏行和点表，换成空格。 */
    private fun clean(text: String): String = text.replace(Regex("[\t\r\n;]"), " ")

    private fun Int?.orEmpty(): String = this?.toString() ?: ""
}
