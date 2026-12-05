package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellFrequencies
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.feature.cellsignal.CellRole
import dev.toolbox.feature.cellsignal.roleOf
import dev.toolbox.feature.track.GeoPoint
import java.time.ZoneId

/** 收集簿从磁盘读到哪一步。 */
internal enum class LoadPhase {
    LOADING,
    READY,

    /** 文件是更新的版本写的：不记录、不写盘，免得弄坏它。 */
    TOO_NEW,

    /** 文件读不出来：同上，但可以清空（旧文件改名留底）另起一本。 */
    UNREADABLE,
}

/** 导出 CSV 的状态。 */
internal enum class ExportStatus {
    IDLE,

    /** 正在写文件，写完交给系统分享面板。 */
    WRITING,

    /** 写文件失败。 */
    WRITE_FAILED,

    /** 文件写好了，但没有能接收它的应用。 */
    SHARE_FAILED,
}

/** 读数区里「现在」那一行。 */
internal sealed interface NowLine {
    /** 还没收到第一份小区信息。 */
    data object Waiting : NowLine

    /** 收到了，但没有服务小区（飞行模式、没卡、无服务）。 */
    data object NoCell : NowLine

    /** 现在连着的小区。[cellId] 没报时为 null。 */
    data class Serving(val operator: String?, val rat: CellRat, val band: String?, val cellId: Long?) : NowLine
}

/**
 * 列表的一行。
 *
 * @property servingNow 这会儿正连着它。
 * @property newToday 今天第一次见到。
 * @property located 有带位置的记录点。
 * @property seen 最近见到的时间。
 */
internal data class CellLogRow(
    val key: String,
    val rat: CellRat,
    val operator: String?,
    val band: String?,
    val bestDbm: Int?,
    val cellId: Long,
    val areaCode: Int?,
    val pci: Int?,
    val servingNow: Boolean,
    val newToday: Boolean,
    val located: Boolean,
    val seen: SeenText,
)

/** 页内详情：一个小区的全部事实和它的记录点。 */
internal data class CellLogDetail(
    val cell: LoggedCell,
    val servingNow: Boolean,
    val seen: SeenText,
    val firstSeen: String,
    val lastSeen: String,
    val frequencyMhz: Double?,
    val map: CellLogMap,
)

/**
 * 基站收集簿的界面状态（纯数据）。
 *
 * @property present 本机有蜂窝模块。
 * @property collecting 用户没有点「暂停收集」。
 * @property running 真的在收：权限就绪、没暂停、收集簿读好了。
 * @property writeFailed 最近一次写盘失败了。
 * @property now 现在连着哪个小区；没在收时为 null。
 * @property hasFix 手上有能用的位置（30 秒内、精度 2 km 内）。
 * @property unidentified 这次打开页面以来见过几个认不全的邻区。
 * @property sessionNew 这次打开页面以来新加了几个小区（触感用）。
 * @property listed 列表里一共有几个（[rows] 最多 [MAX_ROWS] 行）。
 */
internal data class CellLogUiState(
    val present: Boolean = true,
    val phase: LoadPhase = LoadPhase.LOADING,
    val collecting: Boolean = true,
    val running: Boolean = false,
    val writeFailed: Boolean = false,
    val total: Int = 0,
    val lteSites: Int = 0,
    val newToday: Int = 0,
    val located: Int = 0,
    val nrCells: Int = 0,
    val now: NowLine? = null,
    val hasFix: Boolean = false,
    val accuracyM: Float? = null,
    val unidentified: Int = 0,
    val sessionNew: Int = 0,
    val sort: CellLogSort = CellLogSort.RECENT,
    val scope: MapScope = MapScope.ALL,
    val rows: List<CellLogRow> = emptyList(),
    val bands: List<String> = emptyList(),
    val networks: List<NetworkCount> = emptyList(),
    val map: CellLogMap = CellLogMap.EMPTY,
    val detail: CellLogDetail? = null,
    val clearArmed: Boolean = false,
    val deleteArmed: Boolean = false,
    val export: ExportStatus = ExportStatus.IDLE,
) {
    val ready: Boolean get() = phase == LoadPhase.READY
    val full: Boolean get() = total >= CellLogBook.MAX_CELLS

    /** 「附近」要当前位置。 */
    val nearbyAvailable: Boolean get() = hasFix

    /** 主按钮（暂停 / 继续）能不能点。 */
    val canToggle: Boolean get() = present && ready

    /** 清空、导出要收集簿读好了、而且有东西。 */
    val canEdit: Boolean get() = ready && total > 0
    val canExport: Boolean get() = canEdit && export != ExportStatus.WRITING

    /** 文件读不出来时也能清空（另起一本）；更新版本写的不行。 */
    val canClear: Boolean get() = canEdit || phase == LoadPhase.UNREADABLE

    /** 列表、足迹图空着时为什么空：读不了的时候不能说「还没收集到」。 */
    val emptyReason: EmptyReason
        get() = when (phase) {
            LoadPhase.LOADING -> EmptyReason.LOADING
            LoadPhase.TOO_NEW, LoadPhase.UNREADABLE -> EmptyReason.BLOCKED
            LoadPhase.READY -> EmptyReason.NOTHING_YET
        }

    /** 读盘、写盘的问题：读不了的时候说读不了，否则说写失败。 */
    val storageProblem: StorageProblem?
        get() = when {
            phase == LoadPhase.TOO_NEW -> StorageProblem.TOO_NEW
            phase == LoadPhase.UNREADABLE -> StorageProblem.UNREADABLE
            writeFailed -> StorageProblem.WRITE_FAILED
            else -> null
        }

    companion object {
        /** 列表最多列这么多行。 */
        const val MAX_ROWS = 100
    }
}

internal enum class StorageProblem { TOO_NEW, UNREADABLE, WRITE_FAILED }

internal enum class EmptyReason {
    LOADING,

    /** 收集簿读不了：不显示也不记录。 */
    BLOCKED,

    /** 读好了，就是还没有。 */
    NOTHING_YET,
}

/** 页面打开期间会变的数据（ViewModel 的内部状态）。 */
internal data class CellLogSession(
    val phase: LoadPhase = LoadPhase.LOADING,
    val book: CellLogBook = CellLogBook(),
    val writeFailed: Boolean = false,
    val unidentified: Set<String> = emptySet(),
    val sessionNew: Int = 0,
    val snapshot: SimCellsSnapshot? = null,
    val fix: LocationFix? = null,
)

/** 用户在页面上的选择。 */
internal data class CellLogControls(
    val collecting: Boolean = true,
    val sort: CellLogSort = CellLogSort.RECENT,
    val scope: MapScope = MapScope.ALL,
    val selected: String? = null,
    val clearArmed: Boolean = false,
    val deleteArmed: Boolean = false,
    val export: ExportStatus = ExportStatus.IDLE,
)

/** 内部状态 → 界面状态，以及从小区信息里挑出要收的东西（纯函数，有单元测试）。 */
internal object CellLogState {

    /** 一张卡的小区列表比这旧就不用（共享流会重放别的页面留下的旧结果）。 */
    const val CELLS_MAX_AGE_NANOS = 30_000_000_000L

    /** 各卡里够新的小区，带着那张卡注册的网络名称。 */
    fun sightings(snapshot: SimCellsSnapshot, nowNanos: Long): List<Sighting> =
        snapshot.sims.flatMap { sim -> freshCells(sim.cells, sim.updatedNanos, nowNanos).map { Sighting(it, sim.operatorName) } }

    private fun freshCells(cells: List<CellIdentityInfo>?, updatedNanos: Long?, nowNanos: Long): List<CellIdentityInfo> =
        if (cells == null || updatedNanos == null || nowNanos - updatedNanos > CELLS_MAX_AGE_NANOS) emptyList() else cells

    /** 这会儿正连着的小区（服务小区、辅小区）的键。 */
    fun servingKeys(snapshot: SimCellsSnapshot?, nowNanos: Long): Set<String> {
        snapshot ?: return emptySet()
        return sightings(snapshot, nowNanos)
            .filter { roleOf(it.cell) != CellRole.NEIGHBOR }
            .mapNotNullTo(HashSet()) { cellLogKey(it.cell) }
    }

    /** 「现在」那一行：先看数据卡，再看别的卡；优先认得出的服务小区。 */
    fun nowLine(snapshot: SimCellsSnapshot?, nowNanos: Long): NowLine {
        snapshot ?: return NowLine.Waiting
        if (snapshot.sims.isEmpty()) return NowLine.NoCell
        val sims = snapshot.sims.sortedByDescending { it.isDataSim }
        var anyFresh = false
        for (sim in sims) {
            if (sim.cells == null || sim.updatedNanos == null || nowNanos - sim.updatedNanos > CELLS_MAX_AGE_NANOS) continue
            anyFresh = true
            val serving = sim.cells.filter { roleOf(it) == CellRole.SERVING }
            val pick = serving.firstOrNull { cellLogKey(it) != null } ?: serving.firstOrNull() ?: continue
            return NowLine.Serving(sim.operatorName, pick.rat, CellFrequencies.bandLabel(pick), pick.cellId)
        }
        return if (anyFresh) NowLine.NoCell else NowLine.Waiting
    }

    /** 能用来记点、画当前位置的定位：30 秒内、精度 2 km 内。 */
    fun usableFix(fix: LocationFix?, nowNanos: Long): LocationFix? = fix?.takeIf {
        val age = nowNanos - it.timestampNanos
        age in 0..CellLogBook.LOCATION_MAX_AGE_MILLIS * 1_000_000 &&
            (it.accuracyMeters == null || it.accuracyMeters <= CellLogBook.LOCATION_MAX_ACCURACY_M)
    }

    fun build(
        session: CellLogSession,
        controls: CellLogControls,
        present: Boolean,
        permissionReady: Boolean,
        nowMillis: Long,
        nowNanos: Long,
        zone: ZoneId,
    ): CellLogUiState {
        val cells = session.book.cells.values
        val running = present && permissionReady && controls.collecting && session.phase == LoadPhase.READY
        val fix = if (running) usableFix(session.fix, nowNanos) else null
        val here = fix?.let { GeoPoint(it.latitude, it.longitude) }
        val serving = if (running) servingKeys(session.snapshot, nowNanos) else emptySet()
        val today = CellLogStats.startOfToday(nowMillis, zone)
        val sorted = CellLogStats.sorted(cells, controls.sort)
        val rows = sorted.take(CellLogUiState.MAX_ROWS).map { c ->
            CellLogRow(
                key = c.key,
                rat = c.rat,
                operator = c.operator,
                band = c.band,
                bestDbm = c.bestDbm,
                cellId = c.cellId,
                areaCode = c.areaCode,
                pci = c.pci,
                servingNow = c.key in serving,
                newToday = c.firstSeenMillis >= today,
                located = c.points.isNotEmpty(),
                seen = CellLogFormat.seenText(c.lastSeenMillis, nowMillis, zone),
            )
        }
        val scope = if (controls.scope == MapScope.NEARBY && here == null) MapScope.ALL else controls.scope
        val places = sorted.mapNotNull { c -> CellLogGeo.representative(c.points)?.let { c.key to GeoPoint(it.lat, it.lon) } }
        val selected = controls.selected?.let { session.book.cells[it] }
        val detail = selected?.let { c ->
            val points = c.points.mapIndexed { i, p -> i.toString() to GeoPoint(p.lat, p.lon) }
            CellLogDetail(
                cell = c,
                servingNow = c.key in serving,
                seen = CellLogFormat.seenText(c.lastSeenMillis, nowMillis, zone),
                firstSeen = CellLogFormat.dateTime(c.firstSeenMillis, zone),
                lastSeen = CellLogFormat.dateTime(c.lastSeenMillis, zone),
                frequencyMhz = CellFrequencies.downlinkMhz(c.rat, c.channel),
                map = CellLogGeo.frame(points, here, MapScope.ALL, emptySet()),
            )
        }
        return CellLogUiState(
            present = present,
            phase = session.phase,
            collecting = controls.collecting,
            running = running,
            writeFailed = session.writeFailed,
            total = cells.size,
            lteSites = CellLogStats.lteSites(cells),
            newToday = cells.count { it.firstSeenMillis >= today },
            located = places.size,
            nrCells = CellLogStats.nrCells(cells),
            now = if (running) nowLine(session.snapshot, nowNanos) else null,
            hasFix = fix != null,
            accuracyM = fix?.accuracyMeters,
            unidentified = session.unidentified.size,
            sessionNew = session.sessionNew,
            sort = controls.sort,
            scope = scope,
            rows = rows,
            bands = CellLogStats.bands(cells),
            networks = CellLogStats.networks(cells),
            map = CellLogGeo.frame(places, here, scope, serving),
            detail = detail,
            clearArmed = controls.clearArmed,
            deleteArmed = controls.deleteArmed,
            export = controls.export,
        )
    }
}
