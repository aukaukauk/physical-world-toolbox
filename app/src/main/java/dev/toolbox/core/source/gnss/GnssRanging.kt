package dev.toolbox.core.source.gnss

import kotlin.math.roundToLong

/*
 * 由 Android 原始观测量算伪距、载波相位（周）、多普勒（Hz）。纯 Kotlin，不碰 android.*，单元测试覆盖。
 *
 * 依据（公开资料）：
 * - Android `GnssMeasurement` / `GnssClock` 的 API 文档：各状态位下 `receivedSvTimeNanos` 的有效范围
 *   （GLONASS 是日内时间、其余是周内时间），测量时刻 = `timeNanos + timeOffsetNanos`，ADR、伪距率的正负号；
 * - 欧洲 GSA《Using GNSS Raw Measurements on Android Devices》白皮书和 Google GPS Measurement Tools
 *   （`ProcessGnssMeas.m`）的做法：接收时刻 = timeNanos + timeOffsetNanos − (FullBiasNanos(1) + BiasNanos(1))，
 *   用整段记录第一个历元的钟差，伪距和载波相位才对着同一个钟；
 * - 各星座的时间基准：GPS / Galileo / QZSS / NavIC / SBAS 周内秒；北斗时比 GPS 时晚 14 秒；GLONASS 是莫斯科时间
 *   （UTC + 3 h）的日内秒，GPS 时换过去要减闰秒、加 3 小时。
 *
 * 大数（纳秒级的 GPS 时约 1.4e18）超出 double 的精度，整数部分全用 Long 算，减到只剩传播时间（约 7e7 ns）
 * 以后才加上亚纳秒的小数部分。
 */

/** 光速（m/s），IS-GPS-200 的取值。 */
const val SPEED_OF_LIGHT_MPS = 299_792_458.0

const val NANOS_PER_SECOND = 1_000_000_000L
const val WEEK_NANOS = 7L * 86_400L * NANOS_PER_SECOND
const val DAY_NANOS = 86_400L * NANOS_PER_SECOND

/** 北斗时（BDT）比 GPS 时晚 14 秒（BDT 起点 2006-01-01 时 GPS − UTC 是 14 秒）。 */
const val BDS_GPS_OFFSET_NANOS = 14L * NANOS_PER_SECOND

/** GLONASS 时是 UTC(SU) + 3 h。 */
const val GLONASS_UTC_OFFSET_NANOS = 3L * 3_600L * NANOS_PER_SECOND

/** Galileo 只锁到 E1C 二次码（或 E5a 二次码）时，卫星时间只在 100 ms 之内有效。 */
const val GALILEO_AMBIGUITY_NANOS = 100_000_000L

/**
 * GPS − UTC 的闰秒数。2017-01-01 起是 18；系统给了 `GnssClock.leapSecond` 时用系统的。
 * 只用于 GLONASS 的时间换算。
 */
const val DEFAULT_LEAP_SECONDS = 18

/** `receivedSvTimeUncertaintyNanos` 超过这个（500 ns ≈ 150 m）就不给伪距，和 gnss_lib_py 的默认阈值一样。 */
const val MAX_SV_TIME_UNCERTAINTY_NANOS = 500L

/**
 * 合理的信号传播时间（含接收机钟差）：地面上收 GPS 约 67–86 ms，北斗 GEO / IGSO 最远约 135 ms。
 * 落在这个范围外说明钟或卫星时间不对（例如芯片报的状态位和数值不符），不给伪距。
 */
const val MIN_TRAVEL_NANOS = 50_000_000L
const val MAX_TRAVEL_NANOS = 160_000_000L

/** Android 的星座编号（和 `GnssStatus.CONSTELLATION_*` 的值相同，这里不引用 android.*）。 */
object RawConstellation {
    const val GPS = 1
    const val SBAS = 2
    const val GLONASS = 3
    const val QZSS = 4
    const val BEIDOU = 5
    const val GALILEO = 6
    const val IRNSS = 7
}

/** `GnssMeasurement.STATE_*` 和 `ADR_STATE_*` 的值（Android API 文档里的常量值）。 */
object RawState {
    const val CODE_LOCK = 1
    const val BIT_SYNC = 2
    const val SUBFRAME_SYNC = 4
    const val TOW_DECODED = 8
    const val MSEC_AMBIGUOUS = 16
    const val SYMBOL_SYNC = 32
    const val GLO_STRING_SYNC = 64
    const val GLO_TOD_DECODED = 128
    const val BDS_D2_BIT_SYNC = 256
    const val BDS_D2_SUBFRAME_SYNC = 512
    const val GAL_E1BC_CODE_LOCK = 1024
    const val GAL_E1C_2ND_CODE_LOCK = 2048
    const val GAL_E1B_PAGE_SYNC = 4096
    const val SBAS_SYNC = 8192
    const val TOW_KNOWN = 16384
    const val GLO_TOD_KNOWN = 32768
    const val SECOND_CODE_LOCK = 65536

    const val ADR_VALID = 1
    const val ADR_RESET = 2
    const val ADR_CYCLE_SLIP = 4
    const val ADR_HALF_CYCLE_RESOLVED = 8
    const val ADR_HALF_CYCLE_REPORTED = 16
}

/**
 * `GnssClock` 的拷贝。系统没给的项为 null（`has…()` 为 false）。
 *
 * @property elapsedRealtimeNanos 芯片把这一历元对到开机时钟（`SystemClock.elapsedRealtimeNanos` 基准）的时刻。
 *   快照的 `timestampNanos` 在没有它时会换成回调到达的时刻，要区分两者（例如授时）时看这一项。
 * @property elapsedRealtimeUncertaintyNanos 上一项的不确定度（68% 置信）。
 */
data class GnssClockData(
    val timeNanos: Long,
    val fullBiasNanos: Long? = null,
    val biasNanos: Double? = null,
    val biasUncertaintyNanos: Double? = null,
    val driftNanosPerSecond: Double? = null,
    val driftUncertaintyNanosPerSecond: Double? = null,
    val hardwareClockDiscontinuityCount: Int = 0,
    val leapSecond: Int? = null,
    val elapsedRealtimeNanos: Long? = null,
    val elapsedRealtimeUncertaintyNanos: Double? = null,
)

/**
 * 算伪距用的钟基准：一段连续观测里固定用第一次拿到的 `fullBiasNanos`、`biasNanos`。
 * [serial] 每重取一次加一（硬件钟不连续），RINEX 写出器据此给所有载波相位置失锁位。
 */
data class ClockReference(
    val fullBiasNanos: Long,
    val biasNanos: Double,
    val discontinuityCount: Int,
    val serial: Int,
)

/**
 * 每次订阅（每次注册回调）一个：第一个有 `fullBiasNanos` 的历元定下基准，以后一直用它；
 * `hardwareClockDiscontinuityCount` 变了（芯片的钟重新开始）就在那一历元重取。
 * 没有 `fullBiasNanos` 的历元返回 null（这一历元没有伪距），基准保留。不是线程安全的，在回调线程上用。
 */
class ClockReferenceTracker {
    var current: ClockReference? = null
        private set

    fun update(clock: GnssClockData?): ClockReference? {
        val full = clock?.fullBiasNanos ?: return null
        val now = current
        if (now == null || now.discontinuityCount != clock.hardwareClockDiscontinuityCount) {
            current = ClockReference(
                fullBiasNanos = full,
                biasNanos = clock.biasNanos?.takeIf { it.isFinite() } ?: 0.0,
                discontinuityCount = clock.hardwareClockDiscontinuityCount,
                serial = (now?.serial ?: -1) + 1,
            )
        }
        return current
    }
}

/** 一条观测量没有伪距的原因。 */
enum class RangeIssue {
    /** 这一历元的钟没有 `fullBiasNanos`（接收机还没定时）。 */
    NO_CLOCK,

    /** 状态位里没有周内秒（GLONASS 是日内秒）：卫星时间只在一个码周期 / 比特 / 子帧之内有效。 */
    NO_TIME_OF_WEEK,

    /** 芯片标了整毫秒模糊（`STATE_MSEC_AMBIGUOUS`）。 */
    MSEC_AMBIGUOUS,

    /** 卫星时间的不确定度超过 [MAX_SV_TIME_UNCERTAINTY_NANOS]。 */
    UNCERTAIN,

    /** 算出来的传播时间不合理（不在 50–160 ms 之间）。 */
    IMPLAUSIBLE,

    /** 这个星座不支持（不认识的星座编号）。 */
    UNSUPPORTED,
}

/** [pseudorangeOf] 的结果：[meters] 和 [issue] 恰好有一个不为 null。 */
data class RangeResult(val meters: Double?, val issue: RangeIssue?, val galileoAmbiguous: Boolean = false) {
    companion object {
        fun of(issue: RangeIssue) = RangeResult(null, issue)
    }
}

/** 把差值折回 (−period/2, period/2]：处理周、日的翻转。 */
internal fun wrapHalf(delta: Long, period: Long): Long = when {
    delta > period / 2 -> delta - period
    delta <= -period / 2 -> delta + period
    else -> delta
}

private fun has(state: Int, bits: Int) = state and bits != 0

/**
 * 一条观测量的伪距（米）。接收时刻用固定的钟基准 [reference]：
 *
 * ```
 * tRx(GPS) = timeNanos + timeOffsetNanos − (fullBiasNanos₀ + biasNanos₀)
 * tTx      = receivedSvTimeNanos（各星座自己的时间基准）
 * 伪距     = (tRx 换到该星座的时间基准 − tTx) × c
 * ```
 *
 * - GPS、QZSS、NavIC、SBAS：周内秒，要 `TOW_DECODED` 或 `TOW_KNOWN`。
 * - 北斗：北斗时的周内秒 = GPS 周内秒 − 14 s，同样要周内秒。
 * - Galileo：有周内秒时同 GPS（GST 和 GPS 时的差 GGTO 只有几十纳秒，忽略）；只锁到二次码时按 100 ms 的模糊度，
 *   传播时间取 20–120 ms 之间的那一个。
 * - GLONASS：日内秒，要 `GLO_TOD_DECODED` 或 `GLO_TOD_KNOWN`；tRx 换成 (GPS 时 − 闰秒 + 3 h) 的日内秒。
 * - 周、日的翻转：差值折回半个周期以内。
 * - 有 `MSEC_AMBIGUOUS`、卫星时间不确定度超过 500 ns、传播时间不在 50–160 ms 的，不给伪距。
 *
 * @param timeNanos 这一历元的 `GnssClock.timeNanos`。
 * @param leapSeconds 系统给的闰秒；null 用 [DEFAULT_LEAP_SECONDS]。
 */
fun pseudorangeOf(
    o: GnssObservation,
    timeNanos: Long,
    reference: ClockReference?,
    leapSeconds: Int? = null,
): RangeResult {
    if (reference == null) return RangeResult.of(RangeIssue.NO_CLOCK)
    val s = o.state
    val tow = has(s, RawState.TOW_DECODED or RawState.TOW_KNOWN)
    val rx = o.receivedSvTimeNanos
    // 接收时刻的整数部分（GPS 时，从 1980-01-06 起的纳秒）；小数部分最后再加
    val whole = timeNanos - reference.fullBiasNanos
    val fraction = o.timeOffsetNanos - reference.biasNanos
    var ambiguous = false
    val travel: Long = when (o.constellationType) {
        RawConstellation.GPS, RawConstellation.QZSS, RawConstellation.IRNSS, RawConstellation.SBAS -> {
            if (!tow) return RangeResult.of(RangeIssue.NO_TIME_OF_WEEK)
            wrapHalf(Math.floorMod(whole, WEEK_NANOS) - rx, WEEK_NANOS)
        }
        RawConstellation.BEIDOU -> {
            if (!tow) return RangeResult.of(RangeIssue.NO_TIME_OF_WEEK)
            wrapHalf(Math.floorMod(whole - BDS_GPS_OFFSET_NANOS, WEEK_NANOS) - rx, WEEK_NANOS)
        }
        RawConstellation.GALILEO -> when {
            tow -> wrapHalf(Math.floorMod(whole, WEEK_NANOS) - rx, WEEK_NANOS)
            has(s, RawState.GAL_E1C_2ND_CODE_LOCK or RawState.SECOND_CODE_LOCK) -> {
                ambiguous = true
                val t = Math.floorMod(
                    Math.floorMod(whole, GALILEO_AMBIGUITY_NANOS) - Math.floorMod(rx, GALILEO_AMBIGUITY_NANOS),
                    GALILEO_AMBIGUITY_NANOS,
                )
                if (t < GALILEO_AMBIGUITY_NANOS / 5) t + GALILEO_AMBIGUITY_NANOS else t
            }
            else -> return RangeResult.of(RangeIssue.NO_TIME_OF_WEEK)
        }
        RawConstellation.GLONASS -> {
            if (!has(s, RawState.GLO_TOD_DECODED or RawState.GLO_TOD_KNOWN)) return RangeResult.of(RangeIssue.NO_TIME_OF_WEEK)
            val leap = (leapSeconds ?: DEFAULT_LEAP_SECONDS).toLong() * NANOS_PER_SECOND
            wrapHalf(Math.floorMod(whole - leap + GLONASS_UTC_OFFSET_NANOS, DAY_NANOS) - rx, DAY_NANOS)
        }
        else -> return RangeResult.of(RangeIssue.UNSUPPORTED)
    }
    // 状态位够了才看这两条：没有周内秒的观测量原因写「没有周内秒」，更有用
    if (has(s, RawState.MSEC_AMBIGUOUS)) return RangeResult.of(RangeIssue.MSEC_AMBIGUOUS)
    if (o.receivedSvTimeUncertaintyNanos > MAX_SV_TIME_UNCERTAINTY_NANOS) return RangeResult.of(RangeIssue.UNCERTAIN)
    val nanos = travel.toDouble() + fraction
    if (!nanos.isFinite() || nanos < MIN_TRAVEL_NANOS || nanos > MAX_TRAVEL_NANOS) return RangeResult.of(RangeIssue.IMPLAUSIBLE)
    return RangeResult(nanos * 1e-9 * SPEED_OF_LIGHT_MPS, null, ambiguous)
}

/**
 * 这一历元的接收时刻（GPS 时，从 1980-01-06 00:00:00 起的纳秒，取整到纳秒）：`timeNanos − (fullBias₀ + bias₀)`。
 * 和 [pseudorangeOf] 用同一个基准，所以含接收机钟差（RINEX 的历元就是接收机钟的读数）。
 */
fun receiverGpsNanos(timeNanos: Long, reference: ClockReference): Long =
    timeNanos - reference.fullBiasNanos - reference.biasNanos.roundToLong()

/** 载波波长（米）；频率无效时 null。 */
fun wavelengthMeters(carrierHz: Double?): Double? =
    carrierHz?.takeIf { it.isFinite() && it > 0 }?.let { SPEED_OF_LIGHT_MPS / it }

/**
 * 载波相位（周）= ADR / 波长。ADR 远离为正，RINEX 的相位也是随距离增大而增大，所以不换号。
 * ADR 状态没有 `ADR_STATE_VALID`、数值无效或没有频率时为 null。
 */
fun carrierPhaseCycles(adrMeters: Double, adrState: Int, carrierHz: Double?): Double? {
    if (adrState and RawState.ADR_VALID == 0 || !adrMeters.isFinite()) return null
    val lambda = wavelengthMeters(carrierHz) ?: return null
    return adrMeters / lambda
}

/** 多普勒（Hz）= −伪距率 / 波长：伪距率远离为正，RINEX 的多普勒接近为正。 */
fun dopplerHz(pseudorangeRateMps: Double, carrierHz: Double?): Double? {
    if (!pseudorangeRateMps.isFinite()) return null
    val lambda = wavelengthMeters(carrierHz) ?: return null
    return -pseudorangeRateMps / lambda
}

/** 给一条观测量填上伪距（[pseudorangeOf]），数据源转换每个历元时调用。 */
fun GnssObservation.withRange(timeNanos: Long, reference: ClockReference?, leapSeconds: Int?): GnssObservation {
    val r = pseudorangeOf(this, timeNanos, reference, leapSeconds)
    return copy(pseudorangeMeters = r.meters, rangeIssue = r.issue, galileoAmbiguous = r.galileoAmbiguous)
}
