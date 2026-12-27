package dev.toolbox.feature.cellsignal

import dev.toolbox.core.source.cellular.CellDisplayReading
import dev.toolbox.core.source.cellular.CellDisplayUnavailable
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellularReading

/*
 * 「5G 图标背后」那张卡的纯计算：系统给的图标类型（TelephonyDisplayInfo）和信号本身对照，得出一句结论。
 * 不碰 Android，单元测试覆盖。
 *
 * 系统常量在这里按值写出（注释里是常量名）：其中 OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE 已标为过时，
 * 直接引用会有编译警告；值是公开 API 的一部分，不会变。
 */

/** `TelephonyManager.NETWORK_TYPE_*`。 */
private const val NETWORK_GPRS = 1
private const val NETWORK_EDGE = 2
private const val NETWORK_UMTS = 3
private const val NETWORK_CDMA = 4
private const val NETWORK_EVDO_0 = 5
private const val NETWORK_EVDO_A = 6
private const val NETWORK_1XRTT = 7
private const val NETWORK_HSDPA = 8
private const val NETWORK_HSUPA = 9
private const val NETWORK_HSPA = 10
private const val NETWORK_IDEN = 11
private const val NETWORK_EVDO_B = 12
private const val NETWORK_LTE = 13
private const val NETWORK_EHRPD = 14
private const val NETWORK_HSPAP = 15
private const val NETWORK_GSM = 16
private const val NETWORK_TD_SCDMA = 17
private const val NETWORK_IWLAN = 18

/** 隐藏的 `NETWORK_TYPE_LTE_CA`：系统本该换成 LTE 再给应用，个别机型会漏出来。 */
private const val NETWORK_LTE_CA = 19
private const val NETWORK_NR = 20

/** `TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_*`。 */
private const val OVERRIDE_LTE_CA = 1
private const val OVERRIDE_LTE_ADVANCED_PRO = 2
private const val OVERRIDE_NR_NSA = 3

/** 已过时的 `OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE`，老系统还会给，当 5G+ 看。 */
private const val OVERRIDE_NR_NSA_MMWAVE = 4
private const val OVERRIDE_NR_ADVANCED = 5

/** 图标类型（页面上写的字样，不是各家系统画出来的图标本身）。 */
enum class IconKind { FIVE_G_PLUS, FIVE_G, LTE_ADVANCED_PRO, LTE_CA, LTE, THREE_G, TWO_G, WIFI_CALLING, UNKNOWN }

/** 结论。 */
enum class IconVerdict { SA, NSA_WITH_NR, NSA_WITHOUT_NR, LTE_CA, LTE_ADVANCED_PRO, AS_SHOWN }

/** 和 5G 载波的关系：数据卡的小区列表里有非邻区的 NR 小区；信号里测得到 NR 一路；都没有。 */
enum class NrLink { SECONDARY_CELL, MEASURED, NONE }

/**
 * 聚合的载波。
 *
 * @property count 载波个数。
 * @property bandwidthsKhz 报了的各载波带宽；可能比 [count] 少（小区列表里只有 LTE 报带宽），也可能为空。
 */
data class CarrierSummary(val count: Int, val bandwidthsKhz: List<Int>) {
    /** 每个载波都报了带宽。 */
    val complete: Boolean get() = bandwidthsKhz.isNotEmpty() && bandwidthsKhz.size == count
    val totalKhz: Int get() = bandwidthsKhz.sum()
}

/**
 * 卡片要显示的全部内容。
 *
 * @property icon 图标类型；拿不到（[unavailable] 不为 null）时为 null。
 * @property networkType 系统认为数据实际走的制式（`NETWORK_TYPE_*`）；拿不到时为 null。
 * @property verdict 结论；拿不到图标类型时为 null。
 * @property mode 按信号本身判断的制式（拿不到图标类型时「数据实际走」一行用它）。
 * @property nrSignal 信号里 NR 那一路（「测得到」时显示它的 SS-RSRP）。
 */
data class CellIconReport(
    val icon: IconKind?,
    val networkType: Int?,
    val verdict: IconVerdict?,
    val unavailable: CellDisplayUnavailable?,
    val mode: CellMode?,
    val nrLink: NrLink,
    val nrSignal: CellSignal?,
    val carriers: CarrierSummary?,
    val cqi: Int?,
) {
    /**
     * 「5G 载波」一行出不出现：结论是 NSA 两种之一时；拿不到图标类型而信号或小区里有 5G 一路时也出现
     * （5G SA 时那一路就是服务小区本身，不叫「载波」，不出现）。
     */
    val showsNrLink: Boolean
        get() = verdict == IconVerdict.NSA_WITH_NR || verdict == IconVerdict.NSA_WITHOUT_NR ||
            (unavailable != null && nrLink != NrLink.NONE && mode != CellMode.NR_SA)

    /**
     * 「数据实际走」一行：拿得到图标类型时按系统给的制式（不认识的制式为 null）；拿不到时按信号本身判断的制式。
     * 两路不混用：系统给了制式却不认识时写「—」，不拿信号的判断去顶。
     */
    val dataNetwork: DataNetwork?
        get() {
            val network = networkType
            return if (unavailable == null && network != null) {
                networkRat(network)?.let(DataNetwork::ByRat)
            } else {
                mode?.let(DataNetwork::ByMode)
            }
        }

    /**
     * 结论句出不出现：图标类型或「数据实际走」任一认不出来（「—」、Wi-Fi 通话等）时不出现，
     * 否则会出现「数据实际走 —」配「图标和底层网络一致」这种对不上的话。
     */
    val showsVerdict: Boolean
        get() = verdict != null && icon != null && icon != IconKind.UNKNOWN &&
            networkType?.let(::networkRat) != null
}

/** 「数据实际走」一行的来源：系统给的制式，或按信号本身判断的制式。 */
sealed interface DataNetwork {
    data class ByRat(val rat: CellRat) : DataNetwork
    data class ByMode(val mode: CellMode) : DataNetwork
}

private fun isLte(networkType: Int) = networkType == NETWORK_LTE || networkType == NETWORK_LTE_CA

/** 图标类型：覆盖类型说了算；没有覆盖（0 或不认识的值）时看制式。 */
fun iconKind(networkType: Int, overrideType: Int): IconKind = when (overrideType) {
    OVERRIDE_NR_ADVANCED, OVERRIDE_NR_NSA_MMWAVE -> IconKind.FIVE_G_PLUS
    OVERRIDE_NR_NSA -> IconKind.FIVE_G
    OVERRIDE_LTE_ADVANCED_PRO -> IconKind.LTE_ADVANCED_PRO
    OVERRIDE_LTE_CA -> IconKind.LTE_CA
    else -> when (networkType) {
        NETWORK_NR -> IconKind.FIVE_G
        NETWORK_LTE, NETWORK_LTE_CA -> IconKind.LTE
        NETWORK_UMTS, NETWORK_HSDPA, NETWORK_HSUPA, NETWORK_HSPA, NETWORK_HSPAP, NETWORK_TD_SCDMA,
        NETWORK_EVDO_0, NETWORK_EVDO_A, NETWORK_EVDO_B, NETWORK_EHRPD,
        -> IconKind.THREE_G
        NETWORK_GPRS, NETWORK_EDGE, NETWORK_GSM, NETWORK_CDMA, NETWORK_1XRTT, NETWORK_IDEN -> IconKind.TWO_G
        NETWORK_IWLAN -> IconKind.WIFI_CALLING
        else -> IconKind.UNKNOWN
    }
}

/** 「数据实际走」一行：制式号 → 制式；不认识的（未知、Wi-Fi 通话等）为 null。 */
fun networkRat(networkType: Int): CellRat? = when (networkType) {
    NETWORK_NR -> CellRat.NR
    NETWORK_LTE, NETWORK_LTE_CA -> CellRat.LTE
    NETWORK_UMTS, NETWORK_HSDPA, NETWORK_HSUPA, NETWORK_HSPA, NETWORK_HSPAP -> CellRat.WCDMA
    NETWORK_TD_SCDMA -> CellRat.TDSCDMA
    NETWORK_GPRS, NETWORK_EDGE, NETWORK_GSM -> CellRat.GSM
    NETWORK_CDMA, NETWORK_EVDO_0, NETWORK_EVDO_A, NETWORK_1XRTT, NETWORK_EVDO_B, NETWORK_EHRPD -> CellRat.CDMA
    else -> null
}

/**
 * 结论。制式是 NR 就是 SA（图标是 5G+ 也一样）；制式是 LTE 而图标是 5G / 5G+ 是 NSA，再按有没有 5G 载波分两种。
 * `OVERRIDE_NETWORK_TYPE_NR_NSA` 的定义是「连着 LTE，并且有 EN-DC 能力或者正连着辅 NR 小区」，所以图标亮 5G
 * 不等于此刻在用 5G。
 */
fun iconVerdict(networkType: Int, overrideType: Int, nr: NrLink): IconVerdict = when {
    networkType == NETWORK_NR -> IconVerdict.SA
    isLte(networkType) && overrideType in setOf(OVERRIDE_NR_NSA, OVERRIDE_NR_NSA_MMWAVE, OVERRIDE_NR_ADVANCED) ->
        if (nr == NrLink.NONE) IconVerdict.NSA_WITHOUT_NR else IconVerdict.NSA_WITH_NR
    overrideType == OVERRIDE_LTE_CA -> IconVerdict.LTE_CA
    overrideType == OVERRIDE_LTE_ADVANCED_PRO -> IconVerdict.LTE_ADVANCED_PRO
    else -> IconVerdict.AS_SHOWN
}

/** 数据卡那一节：标出的数据卡；没有标出时取第一张。 */
internal fun dataSim(sims: List<SimSection>): SimSection? = sims.firstOrNull { it.dataSim } ?: sims.firstOrNull()

/**
 * 和 5G 载波的关系：数据卡的小区里有 NR 而且不是邻区 → 已连上；否则信号里有 NR 一路 → 测得到
 * （`SignalStrength.getCellSignalStrengths()` 只返回有效的几路，有 NR 就说明调制解调器在测它）；都没有 → 没有。
 * 没有位置权限时小区列表为空，只靠信号判断。
 */
fun nrLink(signals: List<CellSignal>, dataSimRows: List<CellRow>): NrLink = when {
    dataSimRows.any { it.rat == CellRat.NR && it.role != CellRole.NEIGHBOR } -> NrLink.SECONDARY_CELL
    signals.any { it.rat == CellRat.NR } -> NrLink.MEASURED
    else -> NrLink.NONE
}

/**
 * 聚合的载波：服务状态报了带宽就按它（个数和各自带宽）；没报时退到数据卡里服务、辅小区的行（个数是行数，
 * 带宽取报了的，只有 LTE 报）。都没有为 null。
 */
fun carrierSummary(bandwidthsKhz: List<Int>, dataSimRows: List<CellRow>): CarrierSummary? {
    if (bandwidthsKhz.isNotEmpty()) return CarrierSummary(bandwidthsKhz.size, bandwidthsKhz)
    val serving = dataSimRows.filter { it.role != CellRole.NEIGHBOR }
    if (serving.isEmpty()) return null
    return CarrierSummary(serving.size, serving.mapNotNull { it.bandwidthKhz })
}

/**
 * 拼出整张卡。[display] 为 null（还在等系统回调）时返回 null；拿不到图标类型时照样返回一份，图标、制式、结论为空，
 * 其余几项照算（它们不靠图标信息）。
 */
fun cellIconReport(display: CellDisplayReading?, reading: CellularReading?, sims: List<SimSection>): CellIconReport? {
    if (display == null) return null
    val signals = reading?.signals.orEmpty()
    val rows = dataSim(sims)?.rows.orEmpty()
    val link = nrLink(signals, rows)
    val nrSignal = signals.firstOrNull { it.rat == CellRat.NR }
    val network = display.networkType.takeIf { display.unavailable == null }
    val override = display.overrideType ?: 0
    return CellIconReport(
        icon = network?.let { iconKind(it, override) },
        networkType = network,
        verdict = network?.let { iconVerdict(it, override, link) },
        unavailable = display.unavailable,
        mode = reading?.mode,
        nrLink = link,
        nrSignal = nrSignal,
        carriers = carrierSummary(reading?.cellBandwidthsKhz.orEmpty(), rows),
        cqi = reading?.primary?.cqi ?: nrSignal?.cqi,
    )
}

/** 带宽 kHz → MHz 的数字：20000 →「20」，1400 →「1.4」，100000 →「100」。 */
fun mhzText(khz: Int): String =
    if (khz % 1000 == 0) (khz / 1000).toString() else "${khz / 1000}.${(khz % 1000) / 100}"
