package dev.toolbox.feature.datasource.radio

import dev.toolbox.core.source.gnss.AdrState
import dev.toolbox.core.source.gnss.CONSTELLATION_ORDER
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.adrStateOf
import dev.toolbox.core.source.gnss.agcL1Db
import dev.toolbox.core.source.gnss.bandOf
import dev.toolbox.core.source.gnss.dualFrequencyCount
import dev.toolbox.core.source.gnss.rowKey
import dev.toolbox.core.source.gnss.satelliteLabel
import dev.toolbox.core.source.gnss.sortedByCn0
import dev.toolbox.feature.datasource.DetailFormat
import dev.toolbox.feature.datasource.NumberStyle
import dev.toolbox.feature.datasource.SourceFormat
import dev.toolbox.feature.datasource.ToolChip

/** 表格最多显示几条（按 C/N0 从高到低的前几条）。 */
const val GNSS_TABLE_ROWS = 10

/** 伪距率、C/N0 都保留一位小数。 */
private val ONE_DECIMAL = NumberStyle(1)

/**
 * 表格的一行，文字都已格式化。
 *
 * @property key 星座 + 编号 + 频段，换序时行跟着这颗星的这个频点走。
 * @property satellite 「G12」「C23」。
 * @property band 「L1」「B1I」「E5a」。
 * @property cn0 「46.1」。
 * @property rate 「+501.2」「−312.4」。
 * @property pseudorange 伪距，千米取整（「21,345」）；这条观测量算不出伪距（还没解出周内时、不确定度太大……）为 null。
 */
data class GnssRow(
    val key: String,
    val satellite: String,
    val band: String,
    val cn0: String,
    val rate: String,
    val adr: AdrState,
    val pseudorange: String? = null,
)

/**
 * GNSS 原始观测量页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有 GNSS。
 * @property status 观测量的状态；还没收到第一份为 null。
 * @property total 这一历元的观测量条数。
 * @property dualFrequency 双频卫星颗数。
 * @property agcDb L1 的 AGC（dB）；系统不报告为 null。
 * @property rows 表格里的前 [GNSS_TABLE_ROWS] 条。
 * @property constellations 这一历元里出现的星座（[CONSTELLATION_ORDER] 的顺序），表格下面的图例用。
 * @property tool 底部按钮链到的工具（卫星天空图）。
 * @property ranged 这一历元里算得出伪距的观测量条数。
 */
data class GnssMeasurementsDetailUiState(
    val present: Boolean = true,
    val status: GnssRawStatus? = null,
    val total: Int = 0,
    val dualFrequency: Int = 0,
    val agcDb: Double? = null,
    val rows: List<GnssRow> = emptyList(),
    val constellations: List<Int> = emptyList(),
    val tool: ToolChip? = null,
    val ranged: Int = 0,
)

/** 一条观测量 → 一行。 */
fun gnssRow(o: GnssObservation): GnssRow = GnssRow(
    key = o.rowKey(),
    satellite = satelliteLabel(o.constellationType, o.svid),
    band = bandOf(o.constellationType, o.carrierFrequencyHz),
    cn0 = DetailFormat.value(o.cn0DbHz.toFloat(), ONE_DECIMAL) ?: "",
    rate = DetailFormat.signed(o.pseudorangeRateMps.toFloat(), ONE_DECIMAL) ?: "",
    adr = adrStateOf(o.adrState),
    pseudorange = o.pseudorangeMeters?.let { SourceFormat.number((it / METERS_PER_KM).toFloat(), 0) },
)

private const val METERS_PER_KM = 1_000.0

/** AGC 一位小数，用正式负号（「−2.1」）。 */
fun agcText(db: Double): String = SourceFormat.number(db.toFloat(), 1)

/**
 * 这一历元里出现的星座，按图例顺序；不在 [CONSTELLATION_ORDER] 里的（不认识的）不列。
 */
fun constellationsIn(observations: List<GnssObservation>): List<Int> {
    val present = observations.mapTo(HashSet()) { it.constellationType }
    return CONSTELLATION_ORDER.filter { it in present }
}

/**
 * 同一颗星同一个频段在一个历元里出现两次（有的芯片 I / Q 两路各报一条）时只留 C/N0 高的那条，表格的行键不重复。
 * 输入已经按 C/N0 排好，所以留第一次出现的。
 */
private fun distinctRows(sorted: List<GnssObservation>): List<GnssObservation> {
    val seen = HashSet<String>()
    return sorted.filter { seen.add(it.rowKey()) }
}

/** 一个历元 → 页面状态。快照为 null（还没开始）时只保留 [base] 里的东西。 */
fun gnssMeasurementsDetailState(
    base: GnssMeasurementsDetailUiState,
    snapshot: GnssMeasurementSnapshot?,
): GnssMeasurementsDetailUiState {
    if (snapshot == null) {
        return base.copy(
            status = null, total = 0, dualFrequency = 0, agcDb = null, rows = emptyList(), constellations = emptyList(),
            ranged = 0,
        )
    }
    val observations = snapshot.observations
    val sorted = distinctRows(sortedByCn0(observations))
    return base.copy(
        status = snapshot.status,
        total = observations.size,
        dualFrequency = dualFrequencyCount(observations),
        agcDb = agcL1Db(snapshot.agc, observations),
        rows = sorted.take(GNSS_TABLE_ROWS).map(::gnssRow),
        constellations = constellationsIn(observations),
        ranged = observations.count { it.pseudorangeMeters != null },
    )
}
