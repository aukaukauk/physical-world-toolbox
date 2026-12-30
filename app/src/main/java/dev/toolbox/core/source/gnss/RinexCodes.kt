package dev.toolbox.core.source.gnss

import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Android 观测量 → RINEX 3.05 的卫星号和观测码（纯 Kotlin，单元测试覆盖）。
 *
 * 观测码 = 类型（C 伪距 / L 载波相位 / D 多普勒 / S 载噪比）+ 波段数字 + 跟踪属性字母，
 * 波段和属性按 RINEX 3.05 第 5.2.17 节的表（Table 14–20）和 Table A2 的定义：
 *
 * | 系统 | 频点 | 波段 | 允许的属性 | 系统不报属性时 |
 * | --- | --- | --- | --- | --- |
 * | GPS G | L1 / L2 / L5 | 1 / 2 / 5 | 1: C S L X P W Y M；2: C D S L X P W Y M；5: I Q X | 1C、2L、5Q |
 * | GLONASS R | G1 / G2 / G3 | 1 / 2 / 3 | 1、2: C P；3: I Q X | 1C、2C、3Q |
 * | Galileo E | E1 / E5a / E5b / E5 / E6 | 1 / 5 / 7 / 8 / 6 | 1、6: A B C X Z；5、7、8: I Q X | 1C、5Q、7Q、8Q、6C |
 * | 北斗 C | B1I / B1C / B2a / B2I·B2b / B2a+b / B3I | 2 / 1 / 5 / 7 / 8 / 6 | 2: I Q X；1: D P X；5、8: D P X；7: I Q X D P Z；6: I Q X D P Z | 2I、1P、5P、7I、8X、6I |
 * | QZSS J | L1 / L2 / L5 / L6 | 1 / 2 / 5 / 6 | 1: C S L X Z E B；2: S L X；5: I Q X D P Z；6: S L X E Z | 1C、2L、5Q、6L |
 * | NavIC I | L5 / S | 5 / 9 | A B C X | 5A、9A |
 * | SBAS S | L1 / L5 | 1 / 5 | 1: C；5: I Q X | 1C、5I |
 *
 * Android 10 起 `GnssMeasurement.getCodeType()` 给的就是这个属性字母（文档：按 RINEX 观测码的写法）；
 * 系统不给时用上表最后一列（手机上最常见的那一路）。给了但不在允许的属性里时这条观测量不写进 RINEX（不猜）。
 *
 * 载波相位的对齐（RINEX 3.05 第 5.2.12 节、Table A23）：同一频点不同支路的相位差 1/4 或 1/2 周，
 * RINEX 3.01 起要求对齐到各频点的参考信号，并在头部 `SYS / PHASE SHIFT` 写明加了多少。Android 文档说
 * 接收机不调整 I / Q 支路之间的 1/4 周（I+Q 组合对齐到 I 支路），所以按 Table A23 加上修正；
 * 表里写着「必须对齐、但修正量取决于实现」的（例如北斗 B2a 导频 L5P、B1C 导频 L1P、Galileo L1X），
 * 不知道该加多少，按标准不写这一路的载波相位（伪距、多普勒、载噪比照写）。
 */

/** 系统字母在文件里的顺序。 */
const val RINEX_SYSTEM_ORDER = "GRECJIS"

/** 一个能写进 RINEX 的信号：哪颗卫星、哪个观测码。 */
data class RinexSignal(
    val system: Char,
    val prn: Int,
    val band: Char,
    val attribute: Char,
    /** 载波频率（Hz）；GLONASS 没有报告载波频率时为 null（这时不知道波长，没有载波相位和多普勒）。 */
    val frequencyHz: Double?,
    /** GLONASS 频道号 k（−7…+6）；其余系统、或不知道时为 null。 */
    val glonassChannel: Int? = null,
) {
    /** 观测码去掉类型字母的部分，例如「1C」。 */
    val code: String = "$band$attribute"

    /** 「G05」。 */
    val satellite: String = system + prn.toString().padStart(2, '0')
}

/** 一条观测量为什么不能写进 RINEX。 */
enum class RinexSkip {
    /** GLONASS 只知道频道号、不知道轨位号（svid 93–106）：RINEX 里卫星号必须是轨位号。 */
    GLONASS_UNKNOWN_SLOT,

    /** 卫星号超出 RINEX 能写的范围、或星座不认识。 */
    UNKNOWN_SATELLITE,

    /** 载波频率对不上任何一个频点。 */
    UNKNOWN_BAND,

    /** 系统报的观测码属性不是这个频点允许的。 */
    UNKNOWN_CODE,
}

/** [rinexSignalOf] 的结果。 */
sealed interface RinexMapping {
    data class Ok(val signal: RinexSignal) : RinexMapping
    data class Skip(val reason: RinexSkip) : RinexMapping
}

private class BandDef(val system: Char, val band: Char, val mhz: Double, val allowed: String, val default: Char, val tolerance: Double = 1.0)

private const val G1_MHZ = 1602.0
private const val G1_STEP_MHZ = 0.5625
private const val G2_MHZ = 1246.0
private const val G2_STEP_MHZ = 0.4375

private val BAND_DEFS: List<BandDef> = listOf(
    BandDef('G', '1', 1575.42, "CSLXPWYM", 'C'),
    BandDef('G', '2', 1227.60, "CDSLXPWYM", 'L'),
    BandDef('G', '5', 1176.45, "IQX", 'Q'),
    // GLONASS FDMA：k = −7…+6，G1 1598.0625–1605.375 MHz、G2 1242.9375–1248.625 MHz
    BandDef('R', '1', G1_MHZ - 0.5 * G1_STEP_MHZ, "CP", 'C', tolerance = 7 * G1_STEP_MHZ + 0.2),
    BandDef('R', '2', G2_MHZ - 0.5 * G2_STEP_MHZ, "CP", 'C', tolerance = 7 * G2_STEP_MHZ + 0.2),
    BandDef('R', '3', 1202.025, "IQX", 'Q'),
    BandDef('E', '1', 1575.42, "ABCXZ", 'C'),
    BandDef('E', '5', 1176.45, "IQX", 'Q'),
    BandDef('E', '7', 1207.14, "IQX", 'Q'),
    BandDef('E', '8', 1191.795, "IQX", 'Q'),
    BandDef('E', '6', 1278.75, "ABCXZ", 'C'),
    BandDef('C', '2', 1561.098, "IQX", 'I'),
    BandDef('C', '1', 1575.42, "DPX", 'P'),
    BandDef('C', '5', 1176.45, "DPX", 'P'),
    BandDef('C', '7', 1207.14, "IQXDPZ", 'I'),
    BandDef('C', '8', 1191.795, "DPX", 'X'),
    BandDef('C', '6', 1268.52, "IQXDPZ", 'I'),
    BandDef('J', '1', 1575.42, "CSLXZEB", 'C'),
    BandDef('J', '2', 1227.60, "SLX", 'L'),
    BandDef('J', '5', 1176.45, "IQXDPZ", 'Q'),
    BandDef('J', '6', 1278.75, "SLXEZ", 'L'),
    BandDef('I', '5', 1176.45, "ABCX", 'A'),
    BandDef('I', '9', 2492.028, "ABCX", 'A'),
    BandDef('S', '1', 1575.42, "C", 'C'),
    BandDef('S', '5', 1176.45, "IQX", 'I'),
)

/** 没有报告载波频率时用的频点（Android 文档：这时是这个星座最常用的那个频点）。 */
private fun defaultMhz(system: Char): Double? = when (system) {
    'C' -> 1561.098
    'I' -> 1176.45
    'R' -> null // GLONASS 各颗星频率不同，不知道频道号就不知道频率
    else -> 1575.42
}

/** 星座编号 + svid → 系统字母和 RINEX 卫星号；写不了时为 null。 */
fun rinexSatellite(constellationType: Int, svid: Int): Pair<Char, Int>? = when (constellationType) {
    RawConstellation.GPS -> if (svid in 1..99) 'G' to svid else null
    RawConstellation.GLONASS -> if (svid in 1..92) 'R' to svid else null
    RawConstellation.GALILEO -> if (svid in 1..99) 'E' to svid else null
    RawConstellation.BEIDOU -> if (svid in 1..99) 'C' to svid else null
    // RINEX 3.05 Table 6：J01–J10 = PRN 193–202
    RawConstellation.QZSS -> when (svid) {
        in 193..202 -> 'J' to svid - 192
        in 1..10 -> 'J' to svid
        else -> null
    }
    RawConstellation.IRNSS -> if (svid in 1..99) 'I' to svid else null
    // SBAS：PRN 120–158 写成 S20–S58
    RawConstellation.SBAS -> if (svid in 120..158) 'S' to svid - 100 else null
    else -> null
}

/** GLONASS 频道号：由载波频率反推（G1、G2 两档），对不上整数档时为 null。 */
fun glonassChannelOf(carrierHz: Double?): Int? {
    val mhz = carrierHz?.takeIf { it.isFinite() && it > 0 }?.div(1e6) ?: return null
    for ((center, step) in listOf(G1_MHZ to G1_STEP_MHZ, G2_MHZ to G2_STEP_MHZ)) {
        val k = (mhz - center) / step
        val r = k.roundToInt()
        if (r in -7..6 && abs(k - r) < 0.05) return r
    }
    return null
}

/** 一条观测量 → RINEX 的卫星号和观测码（见文件开头的表）。 */
fun rinexSignalOf(o: GnssObservation): RinexMapping {
    if (o.constellationType == RawConstellation.GLONASS && o.svid in 93..106) {
        return RinexMapping.Skip(RinexSkip.GLONASS_UNKNOWN_SLOT)
    }
    val (system, prn) = rinexSatellite(o.constellationType, o.svid) ?: return RinexMapping.Skip(RinexSkip.UNKNOWN_SATELLITE)
    val reported = o.carrierFrequencyHz?.takeIf { it.isFinite() && it > 0 }
    val mhz = reported?.div(1e6) ?: defaultMhz(system)
    val def = mhz?.let { f ->
        var nearest: BandDef? = null
        var distance = Double.POSITIVE_INFINITY
        for (i in BAND_DEFS.indices) {
            val band = BAND_DEFS[i]
            if (band.system != system) continue
            val d = abs(f - band.mhz)
            if (d <= band.tolerance && d < distance) {
                nearest = band
                distance = d
            }
        }
        nearest
    } ?: run {
        // GLONASS 没有频率：只能当作 G1（手机上的 GLONASS 几乎都是 G1），不知道波长
        if (system == 'R' && reported == null) BAND_DEFS.first { it.system == 'R' && it.band == '1' } else null
    } ?: return RinexMapping.Skip(RinexSkip.UNKNOWN_BAND)
    val code = o.codeType?.trim()?.uppercase()
    val attribute = when {
        code.isNullOrEmpty() -> def.default
        code.length == 1 && code[0] in def.allowed -> code[0]
        else -> return RinexMapping.Skip(RinexSkip.UNKNOWN_CODE)
    }
    val channel = if (system == 'R') glonassChannelOf(reported) else null
    val hz = when {
        reported != null -> reported
        system == 'R' -> null
        else -> def.mhz * 1e6
    }
    return RinexMapping.Ok(RinexSignal(system, prn, def.band, attribute, hz, channel))
}

/**
 * 写进 RINEX 前给原始载波相位加的修正（周），RINEX 3.05 Table A23。参考信号是 0；
 * 不知道该加多少（「必须对齐」但取决于实现）时为 null，这一路不写载波相位。
 */
fun phaseShiftCycles(system: Char, code: String): Double? = when (system) {
    'G' -> when (code) {
        "1C", "5I", "5X", "2P", "2W", "2D", "2N" -> 0.0
        "1S", "1L", "1X", "1P", "1W", "1N" -> 0.25
        "5Q", "2S", "2L", "2X" -> -0.25
        else -> null
    }
    'R' -> when (code) {
        "1C", "2C", "3I", "3X" -> 0.0
        "1P", "2P" -> 0.25
        else -> null
    }
    'E' -> when (code) {
        "1B", "5I", "5X", "7I", "7X", "8I", "8X", "6B" -> 0.0
        "1C" -> 0.5
        "6C" -> -0.5
        "5Q", "7Q", "8Q" -> -0.25
        else -> null
    }
    'C' -> when (code) {
        "2I", "2X", "1D", "5D", "5X", "7I", "7X", "7D", "8D", "8X", "6I", "6X", "6D" -> 0.0
        "7Q" -> -0.25
        else -> null
    }
    'J' -> when (code) {
        "1C", "2S", "2L", "2X", "5I", "5X", "5D", "6S", "6L", "6X" -> 0.0
        "1S", "1L", "1X" -> 0.25
        "5Q", "5P" -> -0.25
        else -> null
    }
    'I' -> when (code) {
        "5A", "5C", "5X", "9A", "9C", "9X" -> 0.0
        else -> null
    }
    // Table A23 没有 SBAS 这一行：只写参考信号（L1 C/A、L5 的 I 支路和 I+Q 组合）
    'S' -> when (code) {
        "1C", "5I", "5X" -> 0.0
        else -> null
    }
    else -> null
}

/** 信号强度指示（RINEX 3.05 第 6.7.2 节）：min(max(int(C/N0 / 6), 1), 9)；没有 C/N0 时为 0（空）。 */
fun signalStrengthIndicator(cn0DbHz: Double): Int =
    if (!cn0DbHz.isFinite() || cn0DbHz <= 0) 0 else (cn0DbHz / 6).toInt().coerceIn(1, 9)
