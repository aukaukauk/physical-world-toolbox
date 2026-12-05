package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellFrequencies
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.feature.cellsignal.CellRole
import dev.toolbox.feature.cellsignal.roleOf
import dev.toolbox.feature.track.GeoPoint
import dev.toolbox.feature.track.TrackMath
import dev.toolbox.ui.haptics.HapticKind
import java.time.Instant
import java.time.ZoneId

/**
 * 小区的一个记录点：在哪见到它、当时信号多强。
 *
 * @property accuracyM 位置精度（米，取整）；系统没给为 null。
 * @property dbm 这个小区当时的信号强度；没报为 null。
 * @property ta 当时的时间提前量原始值；只有和这个小区有连接时才有。
 * @property timeMillis 墙上时间。
 */
internal data class CellPoint(
    val lat: Double,
    val lon: Double,
    val accuracyM: Int?,
    val dbm: Int?,
    val ta: Int?,
    val timeMillis: Long,
)

/**
 * 收集簿里的一个小区。
 *
 * @property cellId LTE 的 ECI、NR 的 NCI、其余制式的 CID。
 * @property areaCode LTE / NR 的 TAC、其余制式的 LAC。GSM 的它是键的一部分，不会变；别的制式取最近一次报的。
 * @property served 当过本机的服务小区或辅小区。
 * @property lastSeenMillis 最近见到的时间，精确到 [CellLogBook.LAST_SEEN_STEP_MILLIS]（不是每份小区信息都改）。
 * @property visits 来过几次：离开超过 [CellLogBook.VISIT_GAP_MILLIS] 再见到算新的一次。
 * @property bestDbm 见过的最强信号；和 [points] 分开记，没定到位时信号再强也只改这一项。
 */
internal data class LoggedCell(
    val rat: CellRat,
    val mcc: String,
    val mnc: String,
    val cellId: Long,
    val areaCode: Int?,
    val pci: Int?,
    val channel: Int?,
    val band: String?,
    val operator: String?,
    val served: Boolean,
    val firstSeenMillis: Long,
    val lastSeenMillis: Long,
    val visits: Int,
    val bestDbm: Int?,
    val points: List<CellPoint>,
) {
    val key: String get() = logKey(rat, mcc, mnc, cellId, areaCode)!!
    val plmn: String get() = "$mcc-$mnc"
}

/** 一份小区信息里的一个小区，带着报它的那张卡注册的网络名称。 */
internal data class Sighting(val cell: CellIdentityInfo, val operator: String?)

/** 收到小区信息时手上的位置。[ageMillis] 是它离现在多久（共享流会重放旧位置）。 */
internal data class LogLocation(val lat: Double, val lon: Double, val accuracyM: Float?, val ageMillis: Long)

/**
 * 一次 [CellLogBook.observe] 的结果。
 *
 * @property added 这次新加进收集簿的小区数。
 * @property dirty 收集簿真的变了（新小区、来访次数、最强信号、记录点……），需要写盘。
 * @property unidentified 这份里认不全的邻区：「制式:信道号:PCI」。不进收集簿，只给页面数个数。
 */
internal data class LogUpdate(val book: CellLogBook, val added: Int, val dirty: Boolean, val unidentified: Set<String>)

/**
 * 收集簿：键（[cellLogKey]）→ 小区。不可变，[observe] 返回新的一本。
 */
internal data class CellLogBook(val cells: Map<String, LoggedCell> = emptyMap()) {

    val size: Int get() = cells.size

    /**
     * 收进一份小区信息。认得出的小区新建或更新，认不出的邻区只放进 [LogUpdate.unidentified]。
     *
     * @param location 手上的位置；太旧（超过 [LOCATION_MAX_AGE_MILLIS]）或太粗（超过 [LOCATION_MAX_ACCURACY_M]）时不记点。
     * @param nowMillis 墙上时间。
     */
    fun observe(sightings: List<Sighting>, location: LogLocation?, nowMillis: Long): LogUpdate {
        val usable = location?.takeIf {
            it.ageMillis in 0..LOCATION_MAX_AGE_MILLIS &&
                (it.accuracyM == null || it.accuracyM <= LOCATION_MAX_ACCURACY_M) &&
                it.lat.isFinite() && it.lon.isFinite()
        }
        val next = LinkedHashMap(cells)
        var added = 0
        var dirty = false
        val unidentified = LinkedHashSet<String>()
        for (s in sightings) {
            val cell = s.cell
            val key = cellLogKey(cell)
            val serving = roleOf(cell) != CellRole.NEIGHBOR
            if (key == null) {
                // 只数邻区：NSA 时正在用的 NR 辅小区常常不报 NCI，算成「认不出的邻区」就说错了
                if (!serving && cell.rat != CellRat.CDMA && (cell.channel != null || cell.pci != null)) {
                    unidentified += "${cell.rat}:${cell.channel}:${cell.pci}"
                }
                continue
            }
            // 卡上注册的网络名称只确定是服务小区的；邻区可能属于别的网络，不沾这个名字
            val operator = if (serving) s.operator?.takeIf { it.isNotBlank() } else null
            val dbm = cell.signal?.power
            val point = usable?.let {
                CellPoint(
                    lat = it.lat,
                    lon = it.lon,
                    accuracyM = it.accuracyM?.let { a -> Math.round(a) },
                    dbm = dbm,
                    ta = cell.signal?.timingAdvance,
                    timeMillis = nowMillis,
                )
            }
            val old = next[key]
            if (old == null) {
                if (next.size >= MAX_CELLS) continue
                next[key] = LoggedCell(
                    rat = cell.rat,
                    mcc = cell.mcc!!,
                    mnc = cell.mnc!!,
                    cellId = cell.cellId!!,
                    areaCode = cell.areaCode,
                    pci = cell.pci,
                    channel = cell.channel,
                    band = CellFrequencies.bandLabel(cell),
                    operator = operator,
                    served = serving,
                    firstSeenMillis = nowMillis,
                    lastSeenMillis = nowMillis,
                    visits = 1,
                    bestDbm = dbm,
                    points = listOfNotNull(point),
                )
                added++
                dirty = true
                continue
            }
            val gap = nowMillis - old.lastSeenMillis
            val updated = old.copy(
                // GSM 的 LAC 在键里，不会变；别的制式运营商重划跟踪区时 TAC 会变，取最新的
                areaCode = if (cell.rat == CellRat.GSM) old.areaCode else cell.areaCode ?: old.areaCode,
                pci = cell.pci ?: old.pci,
                channel = cell.channel ?: old.channel,
                band = CellFrequencies.bandLabel(cell) ?: old.band,
                operator = operator ?: old.operator,
                served = old.served || serving,
                lastSeenMillis = if (gap >= LAST_SEEN_STEP_MILLIS) nowMillis else old.lastSeenMillis,
                visits = if (gap >= VISIT_GAP_MILLIS) old.visits + 1 else old.visits,
                bestDbm = maxOfNullable(old.bestDbm, dbm),
                points = if (point == null) old.points else withPoint(old.points, point),
            )
            if (updated != old) {
                next[key] = updated
                dirty = true
            }
        }
        return LogUpdate(if (dirty) CellLogBook(next) else this, added, dirty, unidentified)
    }

    /** 删掉一个小区。 */
    fun remove(key: String): CellLogBook = if (key in cells) CellLogBook(cells - key) else this

    companion object {
        /** 收集簿最多这么多个小区，满了不再收新的。 */
        const val MAX_CELLS = 5000

        /** 每个小区最多记这么多个点。 */
        const val MAX_POINTS = 6

        /** 同一个小区的两个记录点至少相距这么远。 */
        const val POINT_SPACING_M = 150.0

        /** 离开这么久再见到，算来了新的一次。 */
        const val VISIT_GAP_MILLIS = 30 * 60_000L

        /** 「最近见到」隔这么久才更新一次：小区信息约 3 秒一份，每份都改的话每次都要写盘。 */
        const val LAST_SEEN_STEP_MILLIS = 5 * 60_000L

        /** 位置比这旧不用（共享流会重放别的页面留下的位置）。 */
        const val LOCATION_MAX_AGE_MILLIS = 30_000L

        /** 位置精度比这差不用。小区覆盖是几百米到几公里，网络定位的精度也够用。 */
        const val LOCATION_MAX_ACCURACY_M = 2_000f

        /**
         * 往已有的记录点里加一个：离每个旧点都够远才加；满了时比最弱的那个强才换掉它，
         * 带时间提前量的点不会被不带的换掉。
         */
        internal fun withPoint(points: List<CellPoint>, point: CellPoint): List<CellPoint> {
            val here = GeoPoint(point.lat, point.lon)
            val farEnough = points.all { TrackMath.distanceMeters(GeoPoint(it.lat, it.lon), here) >= POINT_SPACING_M }
            if (!farEnough) return points
            if (points.size < MAX_POINTS) return points + point
            val newDbm = point.dbm ?: return points
            val weakest = points.withIndex()
                .filter { point.ta != null || it.value.ta == null }
                .minByOrNull { it.value.dbm ?: Int.MIN_VALUE }
                ?: return points
            val weakestDbm = weakest.value.dbm ?: Int.MIN_VALUE
            if (newDbm <= weakestDbm) return points
            return points.toMutableList().also { it[weakest.index] = point }
        }

        private fun maxOfNullable(a: Int?, b: Int?): Int? = when {
            a == null -> b
            b == null -> a
            else -> maxOf(a, b)
        }
    }
}

/**
 * 收集簿的键。网络号和小区号都有才收：LTE、NR、WCDMA、TD-SCDMA 是「制式|mcc|mnc|小区号」
 * （3GPP 的全球小区标识不含 TAC，跟踪区重划时同一个小区不会记成两条）；GSM 的 CID 只在位置区内唯一，
 * 键里再带 LAC，没有 LAC 不收；CDMA 不收。认不全返回 null。
 */
internal fun cellLogKey(cell: CellIdentityInfo): String? =
    logKey(cell.rat, cell.mcc ?: return null, cell.mnc ?: return null, cell.cellId ?: return null, cell.areaCode)

internal fun logKey(rat: CellRat, mcc: String, mnc: String, cellId: Long, areaCode: Int?): String? = when (rat) {
    CellRat.CDMA -> null
    CellRat.GSM -> areaCode?.let { "GSM|$mcc|$mnc|$it|$cellId" }
    else -> "$rat|$mcc|$mnc|$cellId"
}

/** LTE 的小区号 ECI = 基站号 eNB × 256 + 扇区号：返回（基站号，扇区号）。 */
internal fun lteSite(eci: Long): Pair<Long, Int> = (eci shr 8) to (eci and 0xFF).toInt()

// ── 列表、统计 ──

/** 列表的排法。 */
internal enum class CellLogSort { RECENT, STRONGEST }

/** 一个网络（mcc-mnc）收集到几个小区。[operator] 取组里最近见到的那个小区记下的名字。 */
internal data class NetworkCount(val plmn: String, val operator: String?, val count: Int)

/** 收集簿的统计和排序（纯函数，有单元测试）。 */
internal object CellLogStats {

    /**
     * 排序：「最近见到」按最近见到降序，「信号最强」按最强信号降序（没有的在后）；相同时按键，顺序稳定。
     */
    fun sorted(cells: Collection<LoggedCell>, sort: CellLogSort): List<LoggedCell> = when (sort) {
        CellLogSort.RECENT -> cells.sortedWith(compareByDescending<LoggedCell> { it.lastSeenMillis }.thenBy { it.key })
        CellLogSort.STRONGEST -> cells.sortedWith(
            compareBy<LoggedCell> { it.bestDbm == null }.thenByDescending { it.bestDbm ?: 0 }.thenBy { it.key },
        )
    }

    /** 本地今天 0 点（墙上时间毫秒）。 */
    fun startOfToday(nowMillis: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

    /** 今天新增：第一次见到不早于本地今天 0 点。 */
    fun newToday(cells: Collection<LoggedCell>, nowMillis: Long, zone: ZoneId): Int {
        val start = startOfToday(nowMillis, zone)
        return cells.count { it.firstSeenMillis >= start }
    }

    /** LTE 基站数：LTE 小区按「网络号 + 基站号」去重。 */
    fun lteSites(cells: Collection<LoggedCell>): Int =
        cells.filter { it.rat == CellRat.LTE }.mapTo(HashSet()) { "${it.plmn}|${lteSite(it.cellId).first}" }.size

    /** 带记录点的小区数。 */
    fun located(cells: Collection<LoggedCell>): Int = cells.count { it.points.isNotEmpty() }

    /** 5G 小区数。 */
    fun nrCells(cells: Collection<LoggedCell>): Int = cells.count { it.rat == CellRat.NR }

    /**
     * 集到的频段：去重后按制式（LTE、NR、WCDMA、TD-SCDMA、GSM）再按频段号排。系统报了几个频段时（「n41/n78」）拆开算。
     * WCDMA、TD-SCDMA 的频段名和 LTE 会撞（都有「B1」），前面带上制式名。
     */
    fun bands(cells: Collection<LoggedCell>): List<String> {
        val tags = HashMap<String, Pair<Int, Int>>() // 文字 → （制式顺序，频段号）
        for (cell in cells) {
            val band = cell.band ?: continue
            for (part in band.split('/')) {
                val name = part.trim().takeIf { it.isNotEmpty() } ?: continue
                val text = bandTag(cell.rat, name)
                tags.getOrPut(text) { BAND_RAT_ORDER.indexOf(cell.rat) to (firstNumber(name) ?: Int.MAX_VALUE) }
            }
        }
        return tags.entries
            .sortedWith(compareBy<Map.Entry<String, Pair<Int, Int>>> { it.value.first }.thenBy { it.value.second }.thenBy { it.key })
            .map { it.key }
    }

    /** 频段标签的文字：LTE、NR、GSM 用频段名本身，WCDMA、TD-SCDMA 前面带制式名。 */
    fun bandTag(rat: CellRat, band: String): String = when (rat) {
        CellRat.WCDMA -> "WCDMA $band"
        CellRat.TDSCDMA -> "TD-SCDMA $band"
        else -> band
    }

    /** 各网络的小区数，多的在前；一样多时按网络号。 */
    fun networks(cells: Collection<LoggedCell>): List<NetworkCount> =
        cells.groupBy { it.plmn }
            .map { (plmn, group) ->
                val named = group.filter { it.operator != null }.maxWithOrNull(compareBy({ it.lastSeenMillis }, { it.key }))
                NetworkCount(plmn, named?.operator, group.size)
            }
            .sortedWith(compareByDescending<NetworkCount> { it.count }.thenBy { it.plmn })

    private val BAND_RAT_ORDER = listOf(CellRat.LTE, CellRat.NR, CellRat.WCDMA, CellRat.TDSCDMA, CellRat.GSM, CellRat.CDMA)

    private fun firstNumber(text: String): Int? = Regex("""\d+""").find(text)?.value?.toIntOrNull()
}

/** 发现新小区的触感：本次新增数变多了才振；清空后归零不振。 */
internal fun discoveryHaptic(from: Int, to: Int): HapticKind? = if (to > from) HapticKind.CONFIRM else null
