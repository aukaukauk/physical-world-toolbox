package dev.toolbox.core.source.gnss

import android.location.GnssMeasurement
import android.location.GnssStatus
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * GNSS 原始观测量的纯计算：星座字母、卫星编号、载波频率 → 频段名、双频卫星、载波相位（ADR）状态、AGC。
 * 只用 Android 的整数常量（编译时内联），不碰对象，单元测试覆盖。
 */

/**
 * 一条原始观测量：一颗卫星在一个频点上的一次测量（`GnssMeasurement`）。
 *
 * @property carrierFrequencyHz 载波频率；系统不报告时为 null，按这个星座的主频点算（见 [bandOf]）。
 * @property cn0DbHz 载噪比 C/N0（dB-Hz）。
 * @property pseudorangeRateMps 伪距率（m/s），正数表示卫星在远离。
 * @property adrState 累积载波相位（ADR）的状态位（`GnssMeasurement.ADR_STATE_*`）。
 * @property agcDb 这条观测量带的 AGC（Android 13 以前每条观测量各带一个）；没有为 null。
 *
 * 下面这些是算伪距、载波相位要用的原始量（`GnssMeasurement` 的同名字段，原样拷贝），都有默认值：
 * 只关心条数、C/N0 的调用方（首页、天空图）不用管它们。伪距由数据源按 [pseudorangeOf] 算好放进
 * [pseudorangeMeters]；算不出来时为 null，原因在 [rangeIssue]。
 *
 * @property state 跟踪状态位（`GnssMeasurement.STATE_*`，见 [RawState]）。
 * @property receivedSvTimeNanos 收到的卫星时间：GLONASS 是日内纳秒，其余是周内纳秒；有效范围看 [state]。
 * @property receivedSvTimeUncertaintyNanos 上一项的不确定度（1σ）。
 * @property timeOffsetNanos 这条观测量的测量时刻相对 `GnssClock.timeNanos` 的偏移（测量时刻 = timeNanos + offset）。
 * @property pseudorangeRateUncertaintyMps 伪距率的不确定度（1σ）。
 * @property adrMeters 累积载波相位（ADR，米），只有 [adrState] 带 `ADR_STATE_VALID` 时有意义。
 * @property adrUncertaintyMeters ADR 的不确定度。
 * @property codeType 观测码的属性字母（Android 10 起，RINEX 的写法，例如 GPS L1 是「C」、L5 是「Q」）；系统不给为 null。
 * @property multipathIndicator 多路径指示（0 不知道、1 检测到、2 没有）。
 * @property pseudorangeMeters 伪距（米）。包含接收机钟差，和载波相位同一个钟。
 * @property rangeIssue 没有伪距的原因；有伪距时为 null。
 * @property galileoAmbiguous Galileo 只锁到 E1C 二次码（没有周内秒）时为 true：伪距是按 100 ms 的模糊度推出来的。
 */
data class GnssObservation(
    val constellationType: Int,
    val svid: Int,
    val carrierFrequencyHz: Double?,
    val cn0DbHz: Double,
    val pseudorangeRateMps: Double,
    val adrState: Int,
    val agcDb: Double? = null,
    val state: Int = 0,
    val receivedSvTimeNanos: Long = 0L,
    val receivedSvTimeUncertaintyNanos: Long = 0L,
    val timeOffsetNanos: Double = 0.0,
    val pseudorangeRateUncertaintyMps: Double = Double.NaN,
    val adrMeters: Double = Double.NaN,
    val adrUncertaintyMeters: Double = Double.NaN,
    val codeType: String? = null,
    val multipathIndicator: Int = 0,
    val pseudorangeMeters: Double? = null,
    val rangeIssue: RangeIssue? = null,
    val galileoAmbiguous: Boolean = false,
)

/** Android 13 起整个历元一组的 AGC（`GnssAutomaticGainControl`）：哪个星座、哪个频点、多少 dB。 */
data class GnssAgc(
    val constellationType: Int,
    val carrierFrequencyHz: Double,
    val levelDb: Double,
)

/** 载波相位（累积 delta range）这一刻能不能用。 */
enum class AdrState {
    /** 有效、连续。 */
    VALID,

    /** 刚重置，累积量从头开始。 */
    RESET,

    /** 检测到周跳。 */
    CYCLE_SLIP,

    /** 没有载波相位（多数手机在省电的间歇跟踪下拿不到）。 */
    INVALID,
}

/** ADR 状态位 → 界面上的四种。重置、周跳优先于有效（这两种情况下「有效」位也可能是 1）。 */
fun adrStateOf(bits: Int): AdrState = when {
    bits and GnssMeasurement.ADR_STATE_RESET != 0 -> AdrState.RESET
    bits and GnssMeasurement.ADR_STATE_CYCLE_SLIP != 0 -> AdrState.CYCLE_SLIP
    bits and GnssMeasurement.ADR_STATE_VALID != 0 -> AdrState.VALID
    else -> AdrState.INVALID
}

/** 星座字母，和 RINEX 一样：G GPS、C 北斗、E Galileo、R GLONASS、J QZSS、I NavIC、S SBAS；不认识的是「?」。 */
fun constellationLetter(type: Int): Char = when (type) {
    GnssStatus.CONSTELLATION_GPS -> 'G'
    GnssStatus.CONSTELLATION_BEIDOU -> 'C'
    GnssStatus.CONSTELLATION_GALILEO -> 'E'
    GnssStatus.CONSTELLATION_GLONASS -> 'R'
    GnssStatus.CONSTELLATION_QZSS -> 'J'
    GnssStatus.CONSTELLATION_IRNSS -> 'I'
    GnssStatus.CONSTELLATION_SBAS -> 'S'
    else -> '?'
}

/** 图例的顺序：G、C、E、R，然后 J、I、S，最后不认识的。 */
val CONSTELLATION_ORDER: List<Int> = listOf(
    GnssStatus.CONSTELLATION_GPS,
    GnssStatus.CONSTELLATION_BEIDOU,
    GnssStatus.CONSTELLATION_GALILEO,
    GnssStatus.CONSTELLATION_GLONASS,
    GnssStatus.CONSTELLATION_QZSS,
    GnssStatus.CONSTELLATION_IRNSS,
    GnssStatus.CONSTELLATION_SBAS,
)

/**
 * 卫星编号「G05」「C23」：星座字母加两位编号。QZSS 的 193–202 写成 J01–J10、SBAS 的 120–158 写成 S20–S58（RINEX 的写法）；
 * GLONASS 不知道轨位时系统给的 93–106（频道号 + 100）照原样写。
 */
fun satelliteLabel(type: Int, svid: Int): String {
    val number = when {
        type == GnssStatus.CONSTELLATION_QZSS && svid in 193..202 -> svid - 192
        type == GnssStatus.CONSTELLATION_SBAS && svid in 120..158 -> svid - 100
        else -> svid
    }
    return constellationLetter(type) + number.toString().padStart(2, '0')
}

/** 一个频段：所属星座、名称、中心频率（MHz）、容差（GLONASS 的 FDMA 各颗星频率不同，容差大）。 */
private class Band(val type: Int, val name: String, val centerMhz: Double, val toleranceMhz: Double = 1.0)

private const val L1 = 1575.42
private const val L2 = 1227.60
private const val L5 = 1176.45
private const val L6 = 1278.75
private const val B1I = 1561.098
private const val B2 = 1207.14
private const val B3I = 1268.52
private const val E5 = 1191.795
private const val G3 = 1202.025
private const val S_BAND = 2492.028

// GLONASS G1 = 1602 + k × 0.5625、G2 = 1246 + k × 0.4375 MHz，k 是 −7 到 +6
private const val G1_CENTER = (1598.0625 + 1605.375) / 2
private const val G1_TOLERANCE = (1605.375 - 1598.0625) / 2 + 0.3
private const val G2_CENTER = (1242.9375 + 1248.625) / 2
private const val G2_TOLERANCE = (1248.625 - 1242.9375) / 2 + 0.3

private val BANDS: List<Band> = run {
    val gps = GnssStatus.CONSTELLATION_GPS
    val sbas = GnssStatus.CONSTELLATION_SBAS
    val glo = GnssStatus.CONSTELLATION_GLONASS
    val qzss = GnssStatus.CONSTELLATION_QZSS
    val bds = GnssStatus.CONSTELLATION_BEIDOU
    val gal = GnssStatus.CONSTELLATION_GALILEO
    val irnss = GnssStatus.CONSTELLATION_IRNSS
    listOf(
        Band(gps, "L1", L1), Band(gps, "L2", L2), Band(gps, "L5", L5),
        Band(sbas, "L1", L1), Band(sbas, "L5", L5),
        Band(glo, "G1", G1_CENTER, G1_TOLERANCE), Band(glo, "G2", G2_CENTER, G2_TOLERANCE), Band(glo, "G3", G3),
        Band(qzss, "L1", L1), Band(qzss, "L2", L2), Band(qzss, "L5", L5), Band(qzss, "L6", L6),
        Band(bds, "B1I", B1I), Band(bds, "B1C", L1), Band(bds, "B2a", L5), Band(bds, "B2I", B2), Band(bds, "B3I", B3I),
        Band(gal, "E1", L1), Band(gal, "E5a", L5), Band(gal, "E5b", B2), Band(gal, "E5", E5), Band(gal, "E6", L6),
        Band(irnss, "L5", L5), Band(irnss, "S", S_BAND),
    )
}

/** 不认识的星座按频率猜一个通用名。 */
private val GENERIC_BANDS = listOf(
    Band(GnssStatus.CONSTELLATION_UNKNOWN, "L1", L1),
    Band(GnssStatus.CONSTELLATION_UNKNOWN, "L2", L2),
    Band(GnssStatus.CONSTELLATION_UNKNOWN, "L5", L5),
)

/** 系统不报告载波频率时，按这个星座的主频点算（Android 文档：没有这一项时就是这个星座最常用的那个频点）。 */
fun primaryFrequencyHz(type: Int): Double = when (type) {
    GnssStatus.CONSTELLATION_GLONASS -> 1602.0e6
    GnssStatus.CONSTELLATION_BEIDOU -> B1I * 1e6
    GnssStatus.CONSTELLATION_IRNSS -> L5 * 1e6
    else -> L1 * 1e6
}

/**
 * 载波频率 → 频段名（L1、L5、B1I、B1C、B2a、E1、E5a、G1……）。没有频率时按主频点；
 * 哪一档都对不上的写成整数兆赫（「1191」），不硬套一个名字。
 */
fun bandOf(type: Int, carrierFrequencyHz: Double?): String {
    val hz = carrierFrequencyHz?.takeIf { it.isFinite() && it > 0.0 } ?: primaryFrequencyHz(type)
    val mhz = hz / 1e6
    val candidates = BAND_INDEX.getOrNull(type) ?: FALLBACK_BANDS
    var best: Band? = null
    var nearest = Double.POSITIVE_INFINITY
    for (band in candidates) {
        val delta = abs(mhz - band.centerMhz)
        if (delta <= band.toleranceMhz && delta < nearest) {
            nearest = delta
            best = band
        }
    }
    return best?.name ?: mhz.roundToInt().toString()
}

// 频段表固定。预分组，避免一个历元按相位、伪距、列表和告警反复分配候选列表。
private val BAND_INDEX = Array(BANDS.maxOf { it.type } + 1) { type ->
    BANDS.filter { it.type == type }.ifEmpty { GENERIC_BANDS }.toTypedArray()
}
private val FALLBACK_BANDS = GENERIC_BANDS.toTypedArray()

/** 表格一行的键：星座、编号、频段。同一历元里同一颗星同一个频段只留一行。 */
fun GnssObservation.rowKey(): String = "$constellationType:$svid:${bandOf(constellationType, carrierFrequencyHz)}"

/** 这一历元里在两个及以上频段都有观测量的卫星有几颗。 */
fun dualFrequencyCount(observations: List<GnssObservation>): Int {
    val firstBand = HashMap<Pair<Int, Int>, String>()
    var dual = 0
    for (o in observations) {
        val key = o.constellationType to o.svid
        val before = firstBand[key]
        // 频段名不为空。空串表示已经见到第二种，第三种或同频重复都不用再判。
        if (before == "") continue
        val band = bandOf(o.constellationType, o.carrierFrequencyHz)
        if (before == null) firstBand[key] = band
        else if (before != band) {
            firstBand[key] = ""
            dual++
        }
    }
    return dual
}

/** 按 C/N0 从高到低；一样时按行键，顺序每次都一样。 */
fun sortedByCn0(observations: List<GnssObservation>): List<GnssObservation> =
    observations.sortedWith { a, b ->
        val strength = b.cn0DbHz.compareTo(a.cn0DbHz)
        if (strength != 0) strength else a.rowKey().compareTo(b.rowKey())
    }

/** 是不是 L1 这一档（1575.42 MHz：GPS L1、Galileo E1、北斗 B1C、QZSS / SBAS L1）。 */
private fun isL1(hz: Double): Boolean = abs(hz / 1e6 - L1) <= 1.0

/**
 * 「AGC L1」那一格：L1 频点上的自动增益（dB）。
 *
 * - Android 13 起用整个历元的 AGC 列表（[agc]）；以前的系统用各条观测量自己带的值（[GnssObservation.agcDb]）。
 * - 先取 GPS 的 L1；没有 GPS 时取 1575.42 MHz 上任何星座的。几条一起时取平均（同一个频点上本来就是同一个前端）。
 * - 都没有时返回 null。
 */
fun agcL1Db(agc: List<GnssAgc>, observations: List<GnssObservation>): Double? {
    val levels: List<GnssAgc> = agc.ifEmpty {
        observations.mapNotNull { o ->
            o.agcDb?.let { GnssAgc(o.constellationType, o.carrierFrequencyHz ?: primaryFrequencyHz(o.constellationType), it) }
        }
    }.filter { it.levelDb.isFinite() && isL1(it.carrierFrequencyHz) }
    val gps = levels.filter { it.constellationType == GnssStatus.CONSTELLATION_GPS }
    val pick = gps.ifEmpty { levels }
    return if (pick.isEmpty()) null else pick.map { it.levelDb }.average()
}
