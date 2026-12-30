package dev.toolbox.feature.cellsignal

import dev.toolbox.core.source.cellular.CellConnection
import dev.toolbox.core.source.cellular.CellFrequencies
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.cellular.SimCells
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import kotlin.math.ceil
import kotlin.math.floor

/*
 * 蜂窝信号页的界面状态和纯计算：信号格数、小区整理（去重、服务小区在前、按信号排）、每张卡一节、60 秒曲线。
 * 单元测试覆盖。
 */

/** 页面的大状态。 */
enum class CellPageStatus { ABSENT, WAITING, AIRPLANE, NO_SIM, NO_SERVICE, LIVE }

fun cellPageStatus(present: Boolean, state: CellState?): CellPageStatus = when {
    !present -> CellPageStatus.ABSENT
    state == null -> CellPageStatus.WAITING
    state == CellState.AIRPLANE -> CellPageStatus.AIRPLANE
    state == CellState.NO_SIM -> CellPageStatus.NO_SIM
    state == CellState.NO_SERVICE -> CellPageStatus.NO_SERVICE
    else -> CellPageStatus.LIVE
}

/**
 * 信号格数（1–5，没有读数为 0）。阈值按制式：LTE 照设计稿 −85 / −95 / −105 / −115 dBm；
 * NR 的 SS-RSRP 高 5 dB 起算；WCDMA、TD-SCDMA 的 RSCP 和 LTE 同一档；GSM、CDMA 按 RSSI。
 */
fun signalBars(signal: CellSignal?): Int {
    val p = signal?.power ?: return 0
    val steps = when (signal.rat) {
        CellRat.LTE, CellRat.WCDMA, CellRat.TDSCDMA -> intArrayOf(-85, -95, -105, -115)
        CellRat.NR -> intArrayOf(-80, -90, -100, -110)
        CellRat.GSM -> intArrayOf(-89, -97, -103, -107)
        CellRat.CDMA -> intArrayOf(-75, -85, -95, -100)
    }
    val above = steps.indexOfFirst { p > it }
    return if (above < 0) 1 else 5 - above
}

/** 小区和本机的关系。 */
enum class CellRole { SERVING, SECONDARY, NEIGHBOR }

/**
 * 小区列表的一行。
 *
 * @property key 行的键（[cellKey]）：制式、信道号、PCI；都没有时制式和小区编号；什么标识都没有时按序号。
 * @property band 频段文字（「B3」「n78」「GSM 900」）；推不出来为 null。
 * @property frequencyMhz 下行中心频率。
 * @property plmn 「460-00」；没有报告为 null。
 * @property stable [key] 每次都指同一个小区。按序号生成的键不是（下一秒同一个序号可能是另一个小区），
 *   这种行不做出现的动画，免得把两个小区当成同一个。
 * @property bandwidthKhz 小区带宽（只有 LTE 报告）。
 */
data class CellRow(
    val key: String,
    val role: CellRole,
    val rat: CellRat,
    val band: String? = null,
    val channel: Int? = null,
    val frequencyMhz: Double? = null,
    val pci: Int? = null,
    val power: Int? = null,
    val quality: Int? = null,
    val sinr: Int? = null,
    val cellId: Long? = null,
    val areaCode: Int? = null,
    val plmn: String? = null,
    val stable: Boolean = true,
    val bandwidthKhz: Int? = null,
)

/**
 * 一个小区跨快照不变的标识（行的键）：
 * - 有信道号或 PCI 时是「制式:信道号:PCI」（和去重同一个规则）；
 * - 都没有但报了小区编号时是「制式:cid:小区编号」；
 * - 什么都没有时为 null：认不出是哪个小区，只能按序号。
 */
fun cellKey(cell: CellIdentityInfo): String? = when {
    cell.channel != null || cell.pci != null -> "${cell.rat}:${cell.channel}:${cell.pci}"
    cell.cellId != null -> "${cell.rat}:cid:${cell.cellId}"
    else -> null
}

/** 一个小区是什么角色：系统说是主 / 辅服务小区的照办；没说时已注册的算服务小区。 */
fun roleOf(cell: CellIdentityInfo): CellRole = when {
    cell.connection == CellConnection.PRIMARY -> CellRole.SERVING
    cell.connection == CellConnection.SECONDARY -> CellRole.SECONDARY
    cell.registered -> CellRole.SERVING
    else -> CellRole.NEIGHBOR
}

fun cellRow(cell: CellIdentityInfo, key: String): CellRow = CellRow(
    key = key,
    role = roleOf(cell),
    rat = cell.rat,
    band = CellFrequencies.bandLabel(cell),
    channel = cell.channel,
    frequencyMhz = CellFrequencies.downlinkMhz(cell.rat, cell.channel),
    pci = cell.pci,
    power = cell.signal?.power,
    quality = cell.signal?.quality,
    sinr = cell.signal?.sinr,
    cellId = cell.cellId,
    areaCode = cell.areaCode,
    plmn = if (cell.mcc != null && cell.mnc != null) "${cell.mcc}-${cell.mnc}" else null,
    bandwidthKhz = cell.bandwidthKhz,
)

/**
 * 整理一张卡报告的小区：
 * 1. 去重：同一制式、同一信道号、同一 PCI 的算同一个小区（有的调制解调器同一个邻区报两次），
 *    留角色更靠前的，一样时留信号强的；信道号和 PCI 都没有的不去重。
 * 2. 排序：服务小区、辅小区、邻区；同一类里信号强的在前，没有信号值的在后；再按制式、信道号、PCI，顺序稳定。
 * 3. 键（[cellKey]）：认不出是哪个小区的按序号，标成不稳定（[CellRow.stable]）；
 *    只有小区编号的两行撞了键（同一个编号报了两次又没去重）时也都退回按序号，键在一张卡里不重复。
 */
fun organizeCells(cells: List<CellIdentityInfo>): List<CellRow> {
    val rows = cells.mapIndexed { i, c ->
        val id = cellKey(c)
        // 去重的分组仍然只看制式、信道号、PCI；两样都没有的不去重
        val group = if (c.channel != null || c.pci != null) id else "#$i"
        Triple(group, i, cellRow(c, id ?: "${c.rat}:#$i").copy(stable = id != null))
    }
    val better = compareBy<CellRow> { it.role.ordinal }.thenByDescending { it.power ?: Int.MIN_VALUE }
    val deduped = rows.groupBy { it.first }.map { (_, same) -> same.minWith { a, b -> better.compare(a.third, b.third) } }
    val clashing = deduped.groupingBy { it.third.key }.eachCount().filterValues { it > 1 }.keys
    val unique = deduped.map { (_, i, row) ->
        if (row.key in clashing) row.copy(key = "${row.rat}:#$i", stable = false) else row
    }
    return unique.sortedWith(
        compareBy<CellRow> { it.role.ordinal }
            .thenByDescending { it.power ?: Int.MIN_VALUE }
            .thenBy { it.rat.ordinal }
            .thenBy { it.channel ?: Int.MAX_VALUE }
            .thenBy { it.pci ?: Int.MAX_VALUE },
    )
}

/**
 * 一张卡的一节。
 *
 * @property received 这张卡回过小区信息（哪怕是空的）。
 */
data class SimSection(
    val slotIndex: Int,
    val operatorName: String?,
    val dataSim: Boolean,
    val received: Boolean,
    val rows: List<CellRow>,
) {
    val servingCount: Int get() = rows.count { it.role != CellRole.NEIGHBOR }
    val neighborCount: Int get() = rows.count { it.role == CellRole.NEIGHBOR }
}

fun simSection(sim: SimCells): SimSection = SimSection(
    slotIndex = sim.slotIndex,
    operatorName = sim.operatorName,
    dataSim = sim.isDataSim,
    received = sim.cells != null,
    rows = organizeCells(sim.cells.orEmpty()),
)

/**
 * 主读数对应的服务小区：数据卡（没有标出数据卡时取第一张卡）的服务小区里，和主读数同一制式的那个；
 * 没有同制式的取第一个服务小区。
 */
fun servingRow(sims: List<SimSection>, rat: CellRat?): CellRow? {
    val sim = sims.firstOrNull { it.dataSim } ?: sims.firstOrNull() ?: return null
    val serving = sim.rows.filter { it.role == CellRole.SERVING }
    return serving.firstOrNull { it.rat == rat } ?: serving.firstOrNull()
}

/** 曲线上的一个点。值为 NaN 时曲线在这里断开。 */
data class SeriesPoint(val timeMillis: Long, val value: Float)

/**
 * 最近 [windowNanos] 的主读数，每秒记一个点（调制解调器几秒才报一次，按秒补上最后一个值，曲线照样往左走）。
 * 没有读数（无服务、飞行模式）时记一个断点，前后两段不连成一条线。不是线程安全的。
 */
class SignalSeries(private val windowNanos: Long = HISTORY_WINDOW_NANOS) {
    private val times = ArrayDeque<Long>()
    private val values = ArrayDeque<Float>()

    fun add(timeNanos: Long, value: Float?) {
        if (times.isNotEmpty() && timeNanos < times.last()) clear()
        val v = value ?: Float.NaN
        // 连续的断点只留一个
        if (v.isNaN() && (values.isEmpty() || values.last().isNaN())) {
            prune(timeNanos)
            return
        }
        times.addLast(timeNanos)
        values.addLast(v)
        prune(timeNanos)
    }

    /** 窗口里的点（时间是毫秒）；一个有效值都没有时为空。 */
    fun points(): List<SeriesPoint> {
        if (values.none { !it.isNaN() }) return emptyList()
        return times.indices.map { SeriesPoint(times[it] / 1_000_000L, values[it]) }
    }

    fun clear() {
        times.clear()
        values.clear()
    }

    private fun prune(nowNanos: Long) {
        while (times.isNotEmpty() && nowNanos - times.first() > windowNanos) {
            times.removeFirst()
            values.removeFirst()
        }
        while (values.isNotEmpty() && values.first().isNaN()) {
            times.removeFirst()
            values.removeFirst()
        }
    }
}

/** 曲线窗口：60 秒（设计稿）。 */
const val HISTORY_WINDOW_NANOS = 60_000_000_000L
const val HISTORY_WINDOW_MILLIS = 60_000L

/** 曲线纵轴：平时 −120 到 −70 dBm；读数超出时按 5 dB 往外扩。 */
data class Span(val lo: Float, val hi: Float)

val BASE_SPAN = Span(-120f, -70f)

/** 列表里强度条的高度（0–1）：和曲线平时的纵轴同一段。 */
fun cellLevel(power: Int?): Float = if (power == null) 0f else ((power - BASE_SPAN.lo) / (BASE_SPAN.hi - BASE_SPAN.lo)).coerceIn(0f, 1f)

fun chartSpan(points: List<SeriesPoint>, base: Span = BASE_SPAN, step: Float = 5f): Span {
    val finite = points.map { it.value }.filter { it.isFinite() }
    if (finite.isEmpty()) return base
    return Span(
        lo = minOf(base.lo, floor(finite.min() / step) * step),
        hi = maxOf(base.hi, ceil(finite.max() / step) * step),
    )
}

/**
 * 蜂窝信号页的状态。纯数据，预览可以直接构造。
 *
 * @property reading 数据卡的信号（不需要权限）。
 * @property cellsReceived 收到过各卡的小区信息（要精确位置权限）。
 * @property sims 每张卡一节，按卡槽顺序。
 * @property serving 主读数对应的服务小区（频段、PCI 用它）。
 * @property locationOn 系统定位开关；关着时系统不给小区信息。
 * @property slot 页面上选的卡槽；没选过为 null，看数据卡。
 */
data class CellSignalUiState(
    val present: Boolean = true,
    val reading: CellularReading? = null,
    val cellsReceived: Boolean = false,
    val sims: List<SimSection> = emptyList(),
    val serving: CellRow? = null,
    val locationOn: Boolean = true,
    val history: List<SeriesPoint> = emptyList(),
    val slot: Int? = null,
) {
    val status: CellPageStatus get() = cellPageStatus(present, reading?.state)
    val primary: CellSignal? get() = reading?.primary?.takeIf { status == CellPageStatus.LIVE }
    val bars: Int get() = signalBars(primary)
    val span: Span get() = chartSpan(history)

    /** 页面现在画的那张卡。 */
    val shown: SimView get() = simView(this)

    /** 去掉曲线的点和读数的时间。这两样每秒都变，剩下的几秒才变一次：页面的版式、数字、小区列表只看剩下的。 */
    fun withoutCurve(): CellSignalUiState = copy(history = emptyList(), reading = reading?.copy(timestampNanos = 0L))
}

/** 数据实际走的网络：数据卡按信号本身判断的制式；另一张卡只有服务小区的制式。 */
sealed interface DataNetwork {
    data class ByRat(val rat: CellRat) : DataNetwork
    data class ByMode(val mode: CellMode) : DataNetwork
}

/** 数据卡那一节：标出的数据卡；没有标出时取第一张。 */
internal fun dataSim(sims: List<SimSection>): SimSection? = sims.firstOrNull { it.dataSim } ?: sims.firstOrNull()

/**
 * 聚合的载波个数：服务状态报了各载波的带宽就数它；没报时数这张卡的服务、辅小区。都没有为 null。
 */
fun carrierCount(bandwidthsKhz: List<Int>, rows: List<CellRow>): Int? =
    bandwidthsKhz.size.takeIf { it > 0 } ?: rows.count { it.role != CellRole.NEIGHBOR }.takeIf { it > 0 }

/**
 * 页面上画的一张卡：主读数、信号格和下面的几格。
 *
 * 数据卡的信号变了系统就报，不需要权限；另一张卡的只能从它的服务小区里来（精确位置权限，几秒一次）。
 *
 * @property index 在 [CellSignalUiState.sims] 里的第几张；还没有卡的列表时为 0。
 * @property dataSim 是数据卡：曲线只有它有。
 * @property network 数据实际走的网络；还不知道为 null。
 * @property carriers 聚合的载波个数。
 */
data class SimView(
    val index: Int,
    val dataSim: Boolean,
    val status: CellPageStatus,
    val signal: CellSignal?,
    val serving: CellRow?,
    val network: DataNetwork?,
    val carriers: Int?,
) {
    val bars: Int get() = signalBars(signal)
}

/** 选中的那张卡；没选过、选的那张拔掉了时是数据卡。 */
fun simView(state: CellSignalUiState): SimView {
    val data = dataSim(state.sims)
    val sim = state.sims.firstOrNull { it.slotIndex == state.slot } ?: data
    val index = state.sims.indexOf(sim).coerceAtLeast(0)
    if (sim == null || sim === data) {
        return SimView(
            index = index,
            dataSim = true,
            status = state.status,
            signal = state.primary,
            serving = state.serving,
            network = state.reading?.mode?.takeIf { state.status == CellPageStatus.LIVE }?.let(DataNetwork::ByMode),
            carriers = carrierCount(state.reading?.cellBandwidthsKhz.orEmpty(), data?.rows.orEmpty()),
        )
    }
    val row = servingRow(listOf(sim), null)
    return SimView(
        index = index,
        dataSim = false,
        status = when {
            state.status == CellPageStatus.AIRPLANE -> CellPageStatus.AIRPLANE
            row != null -> CellPageStatus.LIVE
            sim.received -> CellPageStatus.NO_SERVICE
            else -> CellPageStatus.WAITING
        },
        signal = row?.let { CellSignal(it.rat, it.power, it.quality, it.sinr) },
        serving = row,
        network = row?.let { DataNetwork.ByRat(it.rat) },
        carriers = carrierCount(emptyList(), sim.rows),
    )
}

fun buildCellState(
    present: Boolean,
    reading: CellularReading?,
    cells: SimCellsSnapshot?,
    history: List<SeriesPoint>,
    slot: Int? = null,
): CellSignalUiState {
    val sims = cells?.sims.orEmpty().map(::simSection)
    val serving = servingRow(sims, reading?.primary?.rat)
    return CellSignalUiState(
        present = present,
        reading = reading,
        cellsReceived = cells != null,
        sims = sims,
        serving = serving,
        locationOn = cells?.locationOn ?: true,
        history = history,
        slot = slot,
    )
}

/** 整数 dBm / dB，负号用「−」。 */
fun signed(value: Int): String = if (value < 0) "−${-value}" else value.toString()

/** 刚开始收的时候每张卡都还没回过结果（[SimCells.cells] 为 null）：先用 [last] 里同一张卡的。定位关着时系统不给小区，不补。 */
fun SimCellsSnapshot.keepingCells(last: SimCellsSnapshot?): SimCellsSnapshot {
    if (last == null || !locationOn) return this
    return copy(
        sims = sims.map { sim ->
            val old = last.sims.firstOrNull { it.subscriptionId == sim.subscriptionId }
            if (sim.cells != null || old == null) sim else sim.copy(cells = old.cells, updatedNanos = old.updatedNanos)
        },
    )
}
