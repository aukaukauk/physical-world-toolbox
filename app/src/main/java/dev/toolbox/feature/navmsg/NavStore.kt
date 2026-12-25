package dev.toolbox.feature.navmsg

import dev.toolbox.core.source.gnss.GnssNavMessage

/**
 * 电文类型（`GnssNavigationMessage.TYPE_*`，数值 = 星座号 × 256 + 子类型）和星座号。
 * 星座号和 `GnssStatus.CONSTELLATION_*` 一致，可以直接交给 `satelliteLabel`。
 */
object NavTypes {
    const val GPS: Int = 1
    const val SBAS: Int = 2
    const val GLONASS: Int = 3
    const val QZSS: Int = 4
    const val BEIDOU: Int = 5
    const val GALILEO: Int = 6
    const val IRNSS: Int = 7

    const val GPS_L1CA: Int = 0x0101
    const val GPS_L2CNAV: Int = 0x0102
    const val GPS_L5CNAV: Int = 0x0103
    const val GPS_CNAV2: Int = 0x0104
    const val SBAS_L1: Int = 0x0201
    const val GLONASS_L1CA: Int = 0x0301
    const val QZSS_L1CA: Int = 0x0401
    const val BEIDOU_D1: Int = 0x0501
    const val BEIDOU_D2: Int = 0x0502
    const val BEIDOU_CNAV1: Int = 0x0503
    const val BEIDOU_CNAV2: Int = 0x0504
    const val GALILEO_INAV: Int = 0x0601
    const val GALILEO_FNAV: Int = 0x0602
    const val IRNSS_L5CA: Int = 0x0701

    fun constellation(type: Int): Int = type ushr 8

    /** 我们解的两种：GPS / QZSS 的 L1 C/A 子帧（同一种格式）。 */
    fun isLnav(type: Int): Boolean = type == GPS_L1CA || type == QZSS_L1CA

    /** 能解出数值的类型。 */
    fun isDecodable(type: Int): Boolean = isLnav(type) || type == GALILEO_INAV

    /** 卫星列表、计数里星座的顺序：G、C、E、R，然后 J、I、S，最后不认识的。 */
    val ORDER: List<Int> = listOf(GPS, BEIDOU, GALILEO, GLONASS, QZSS, IRNSS, SBAS)
}

/** 一条电文的处理结果。 */
enum class NavVerdict {
    /** GPS：十个字都过了我们自己的奇偶校验。 */
    PARITY_OK,

    /** GPS：前导对，奇偶校验没过，只计数。 */
    PARITY_FAILED,

    /** GPS：我们的校验没过，按「信任芯片」解出来的。 */
    TRUSTED,

    /** Galileo：CRC 对上了。 */
    CRC_OK,

    /** Galileo：CRC 没对上，只计数。 */
    CRC_FAILED,

    /** 长度、前导、偶奇标志不对：格式不认识，只计数。 */
    BAD_FORMAT,

    /** 不解的星座和类型：只计数、显示原始字节。 */
    NOT_DECODED,
}

/**
 * 最近收到的一条电文（「最近的电文」卡片的一行）。
 *
 * @property subframe GPS / QZSS / 北斗是子帧号（GPS 解出来时以电文里的为准）；Galileo I/NAV 是字类型；其余为 null。
 * @property page GPS 子帧 4、5 和北斗的页号；没有为 null。
 * @property hex 原始字节的十六进制，每 4 字节一组。
 */
data class NavRecent(
    val seq: Long,
    val type: Int,
    val svid: Int,
    val subframe: Int?,
    val page: Int?,
    val verdict: NavVerdict,
    val hex: String,
) {
    val constellation: Int get() = NavTypes.constellation(type)
}

/** 一颗星的星历显示什么。 */
sealed interface NavSatDetail {
    /**
     * 星历齐了：半长轴（米）、偏心率、倾角（度）、健康（不知道为 null）。
     * [trusted] 为 true 表示有页是按「信任芯片」解的。
     */
    data class Ephemeris(
        val semiMajorAxisMeters: Double,
        val eccentricity: Double,
        val inclinationDeg: Double,
        val healthy: Boolean?,
        val trusted: Boolean,
    ) : NavSatDetail

    /** 星历还没齐：同一版（IOD 相同）已有 [pages] 页，共要 [total] 页。 */
    data class Partial(val pages: Int, val total: Int, val trusted: Boolean) : NavSatDetail

    /** 这颗星只来过我们不解的类型。 */
    data object NotDecoded : NavSatDetail
}

/** 卫星列表的一行。[constellation] 是星座号（同 `GnssStatus`）。 */
data class NavSatRow(val constellation: Int, val svid: Int, val count: Int, val detail: NavSatDetail) {
    val key: Int get() = constellation * 1000 + svid
}

/** 各星座收到的条数。QZSS、SBAS、NavIC 和不认识的都算「其他」。 */
data class NavCounts(
    val gps: Int = 0,
    val beidou: Int = 0,
    val galileo: Int = 0,
    val glonass: Int = 0,
    val other: Int = 0,
)

/** 闰秒信息从哪个星座来。 */
enum class LeapSource { GPS, GALILEO }

/**
 * 闰秒：[current] 是当前的 GPS（或 Galileo）− UTC 整秒数。
 * [upcomingEpochDay] 是预告的闰秒在哪一天（UTC 日期，从 1970-01-01 起的天数）末尾生效，[upcomingValue] 是生效后的值；
 * 没有预告（两个值相等）时都为 null。
 */
data class NavLeap(
    val current: Int,
    val source: LeapSource,
    val upcomingEpochDay: Long? = null,
    val upcomingValue: Int? = null,
)

/** GPS 第 18 页的 Klobuchar 八项。 */
data class GpsIono(val alpha: List<Double>, val beta: List<Double>)

/** Galileo 字类型 5 的 NeQuick 三项（原样，不换算）。 */
data class GalileoIono(val ai0: Double, val ai1: Double, val ai2: Double)

/**
 * [NavStore] 交给界面的快照（不可变）。
 *
 * @property satellites 排好序、最多 [NavStore.MAX_ROWS] 行。
 * @property ephemerisSatellites 星历齐了的卫星颗数。
 * @property decodableSatellites 收到过电文、我们也能解出星历的卫星颗数。
 * @property recent 最近 [NavStore.RECENT] 条，新的在前。
 * @property trustChip 正处在「信任芯片」模式（见 [NavStore]）。
 * @property gpsWeek 最近一个子帧 1 里的周数（已还原成完整周）；[gpsTow] 是最近一个 GPS 子帧的周内秒。
 */
data class NavUiData(
    val total: Int = 0,
    val counts: NavCounts = NavCounts(),
    val leap: NavLeap? = null,
    val ephemerisSatellites: Int = 0,
    val gpsIono: GpsIono? = null,
    val galileoIono: GalileoIono? = null,
    val satellites: List<NavSatRow> = emptyList(),
    val decodableSatellites: Int = 0,
    val recent: List<NavRecent> = emptyList(),
    val trustChip: Boolean = false,
    val gpsWeek: Int? = null,
    val gpsTow: Long? = null,
)

/**
 * 导航电文的归约：每来一条调 [accept]，要显示时取 [snapshot]。不是线程安全的，只在一个协程里用。
 *
 * - GPS / QZSS L1 C/A：自己做奇偶校验，过了才解数值（[GpsLnav]）。星历要子帧 1、2、3 的版本号（IODC 低 8 位、IODE）
 *   相同才算齐；来了一页不同版本的，和它不同版本的旧页作废。
 * - 「信任芯片」退路：累计收到 [TRUST_AFTER] 条以上 GPS 子帧而自己的校验一条都没过时，对系统标了校验通过 / 已修正
 *   （status 1、2）、HOW 子帧号和系统给的一致的子帧，直接取位解（[GpsLnav.decode] 的 trustSubframe）。
 *   之后只要有一条自己校验通过就退出，不再信任。
 * - Galileo I/NAV：CRC-24Q 对上才解（[GalileoInav]）；字类型 1–4 的 IODnav 相同才算星历齐了。
 * - 其余类型只按星座、卫星计数，原始字节照列。
 */
class NavStore {
    private class Sat(val constellation: Int, val svid: Int) {
        var count = 0
        var decodable = false

        // GPS：三页和各自是否按「信任芯片」解的
        var clock: LnavClock? = null
        var clockTrusted = false
        var eph2: LnavEphemeris2? = null
        var eph2Trusted = false
        var eph3: LnavEphemeris3? = null
        var eph3Trusted = false

        // Galileo：四页
        var gal1: InavEphemeris1? = null
        var gal2: InavEphemeris2? = null
        val galRest = HashMap<Int, Int>()
        var galHealth: Int? = null
    }

    private val sats = HashMap<Int, Sat>()
    private val recent = ArrayDeque<NavRecent>()
    private var seq = 0L
    private var total = 0
    private var gps = 0
    private var beidou = 0
    private var galileo = 0
    private var glonass = 0
    private var other = 0

    private var gpsLeap: NavLeap? = null
    private var gpsLeapSeq = -1L
    private var galLeap: NavLeap? = null
    private var galLeapSeq = -1L
    private var gpsIono: GpsIono? = null
    private var galIono: GalileoIono? = null
    private var gpsWeek: Int? = null
    private var gpsTow: Long? = null

    /** 历书收到了哪几颗（GPS 子帧 4、5 里 SV ID 1–32 的页）。 */
    private val almanac = HashSet<Int>()

    private var lnavFrames = 0
    private var ownParityPassed = false

    /** 收到过历书页的 GPS 卫星颗数。 */
    val almanacSatellites: Int get() = almanac.size

    /** 现在是不是「信任芯片」模式。 */
    val trustChip: Boolean get() = !ownParityPassed && lnavFrames >= TRUST_AFTER

    /**
     * 收下一条电文。
     *
     * @param referenceWeek 由系统时间算的 GPS 周（[GpsCalendar.referenceWeek]），用来还原截短的周数。
     */
    fun accept(message: GnssNavMessage, referenceWeek: Int) {
        val seqNow = seq++
        total++
        val constellation = NavTypes.constellation(message.type)
        when (constellation) {
            NavTypes.GPS -> gps++
            NavTypes.BEIDOU -> beidou++
            NavTypes.GALILEO -> galileo++
            NavTypes.GLONASS -> glonass++
            else -> other++
        }
        val sat = sats.getOrPut(constellation * 1000 + message.svid) { Sat(constellation, message.svid) }
        sat.count++
        if (NavTypes.isDecodable(message.type)) sat.decodable = true

        var subframe: Int? = null
        var page: Int? = null
        val verdict = when {
            NavTypes.isLnav(message.type) -> {
                val result = acceptLnav(sat, message, referenceWeek, seqNow)
                subframe = (result as? LnavResult.Decoded)?.subframe?.subframeId ?: message.submessageId.takeIf { it in 1..5 }
                page = message.messageId.takeIf { it in 1..25 && subframe in 4..5 }
                when (result) {
                    is LnavResult.Decoded -> if (result.trusted) NavVerdict.TRUSTED else NavVerdict.PARITY_OK
                    LnavResult.ParityFailed -> NavVerdict.PARITY_FAILED
                    LnavResult.BadFormat -> NavVerdict.BAD_FORMAT
                }
            }
            message.type == NavTypes.GALILEO_INAV -> {
                val result = GalileoInav.decode(message.data)
                subframe = (result as? InavResult.Decoded)?.word?.wordType ?: message.submessageId.takeIf { it >= 0 }
                when (result) {
                    is InavResult.Decoded -> {
                        acceptInav(sat, result.word, referenceWeek, seqNow)
                        NavVerdict.CRC_OK
                    }
                    InavResult.CrcFailed -> NavVerdict.CRC_FAILED
                    InavResult.BadFormat -> NavVerdict.BAD_FORMAT
                }
            }
            else -> {
                if (message.type == NavTypes.BEIDOU_D1 || message.type == NavTypes.BEIDOU_D2) {
                    subframe = message.submessageId.takeIf { it in 1..5 }
                    page = message.messageId.takeIf { it > 0 }
                }
                NavVerdict.NOT_DECODED
            }
        }
        recent.addFirst(
            NavRecent(seqNow, message.type, message.svid, subframe, page, verdict, NavFormat.hex(message.data)),
        )
        while (recent.size > RECENT) recent.removeLast()
    }

    private fun acceptLnav(sat: Sat, message: GnssNavMessage, referenceWeek: Int, seqNow: Long): LnavResult {
        lnavFrames++
        val allowTrust = trustChip && (message.status == STATUS_PARITY_PASSED || message.status == STATUS_PARITY_REBUILT)
        val result = GpsLnav.decode(message.data, trustSubframe = message.submessageId.takeIf { allowTrust })
        if (result !is LnavResult.Decoded) return result
        if (!result.trusted) ownParityPassed = true
        val trusted = result.trusted
        val sf = result.subframe
        gpsTow = sf.tow
        when (sf) {
            is LnavClock -> {
                gpsWeek = GpsCalendar.fullWeek(sf.week10, 10, referenceWeek)
                keepGpsVersion(sat, sf.iodc and 0xFF)
                sat.clock = sf
                sat.clockTrusted = trusted
            }
            is LnavEphemeris2 -> {
                keepGpsVersion(sat, sf.iode)
                sat.eph2 = sf
                sat.eph2Trusted = trusted
            }
            is LnavEphemeris3 -> {
                keepGpsVersion(sat, sf.iode)
                sat.eph3 = sf
                sat.eph3Trusted = trusted
            }
            // QZSS 同一位置播的是自己的一套（电离层系数针对日本一带），不能顶替卡片上标着 GPS 的那一套
            is LnavIonoUtc -> if (NavTypes.constellation(message.type) == NavTypes.GPS) {
                gpsIono = GpsIono(sf.alpha, sf.beta)
                gpsLeap = leap(sf.deltaTls, sf.deltaTlsf, sf.wnLsf, sf.dn, referenceWeek, LeapSource.GPS, weekOffset = 0)
                gpsLeapSeq = seqNow
            }
            is LnavPage -> if (sf.svId in 1..32) almanac += sf.svId
        }
        return result
    }

    /** 新来一页的版本号是 [iod]：和它不同版本的旧页作废。 */
    private fun keepGpsVersion(sat: Sat, iod: Int) {
        if (sat.clock?.let { it.iodc and 0xFF } != iod) sat.clock = null
        if (sat.eph2?.iode != iod) sat.eph2 = null
        if (sat.eph3?.iode != iod) sat.eph3 = null
    }

    private fun acceptInav(sat: Sat, word: InavWord, referenceWeek: Int, seqNow: Long) {
        when (word) {
            is InavEphemeris1 -> {
                keepGalileoVersion(sat, word.iodNav)
                sat.gal1 = word
            }
            is InavEphemeris2 -> {
                keepGalileoVersion(sat, word.iodNav)
                sat.gal2 = word
            }
            is InavEphemerisRest -> {
                keepGalileoVersion(sat, word.iodNav)
                sat.galRest[word.wordType] = word.iodNav
            }
            is InavIono -> {
                galIono = GalileoIono(word.ai0, word.ai1, word.ai2)
                sat.galHealth = word.e1bHealth
            }
            is InavUtc -> {
                galLeap = leap(
                    word.deltaTls, word.deltaTlsf, word.wnLsf, word.dn, referenceWeek, LeapSource.GALILEO,
                    weekOffset = GpsCalendar.GALILEO_WEEK_OFFSET,
                )
                galLeapSeq = seqNow
            }
            is InavTime, is InavGgto, is InavOther -> Unit
        }
    }

    private fun keepGalileoVersion(sat: Sat, iod: Int) {
        if (sat.gal1?.iodNav != iod) sat.gal1 = null
        if (sat.gal2?.iodNav != iod) sat.gal2 = null
        sat.galRest.entries.removeAll { it.value != iod }
    }

    /**
     * 闰秒和预告。[weekOffset] 是这个星座的周数比 GPS 周少多少（Galileo 1024）：截短的 8 位周数按
     * 「参考周 − weekOffset」还原，再加回去换成 GPS 周。两个值相等时那组周数、天数指的是上一次调整，不给日期。
     */
    private fun leap(
        current: Int,
        future: Int,
        wnLsf: Int,
        dn: Int,
        referenceWeek: Int,
        source: LeapSource,
        weekOffset: Int,
    ): NavLeap {
        if (future == current || dn !in 1..7) return NavLeap(current, source)
        val week = GpsCalendar.fullWeek(wnLsf, 8, referenceWeek - weekOffset) + weekOffset
        return NavLeap(current, source, GpsCalendar.leapEpochDay(week, dn), future)
    }

    /** 清空所有计数和解出来的内容（「信任芯片」的判断也从头来）。 */
    fun clear() {
        sats.clear()
        recent.clear()
        almanac.clear()
        total = 0
        gps = 0
        beidou = 0
        galileo = 0
        glonass = 0
        other = 0
        gpsLeap = null
        gpsLeapSeq = -1
        galLeap = null
        galLeapSeq = -1
        gpsIono = null
        galIono = null
        gpsWeek = null
        gpsTow = null
        lnavFrames = 0
        ownParityPassed = false
    }

    fun snapshot(): NavUiData {
        val rows = sats.values
            .map { NavSatRow(it.constellation, it.svid, it.count, detail(it)) }
            .sortedWith(compareBy({ orderOf(it.constellation) }, { it.svid }))
        return NavUiData(
            total = total,
            counts = NavCounts(gps, beidou, galileo, glonass, other),
            leap = if (galLeapSeq > gpsLeapSeq) galLeap else gpsLeap,
            ephemerisSatellites = rows.count { it.detail is NavSatDetail.Ephemeris },
            gpsIono = gpsIono,
            galileoIono = galIono,
            satellites = rows.take(MAX_ROWS),
            decodableSatellites = rows.count { it.detail !is NavSatDetail.NotDecoded },
            recent = recent.toList(),
            trustChip = trustChip,
            gpsWeek = gpsWeek,
            gpsTow = gpsTow,
        )
    }

    private fun detail(sat: Sat): NavSatDetail {
        if (!sat.decodable) return NavSatDetail.NotDecoded
        if (sat.constellation == NavTypes.GALILEO) {
            val e1 = sat.gal1
            val e2 = sat.gal2
            val pages = listOfNotNull(e1, e2).size + sat.galRest.size
            if (e1 != null && e2 != null && pages == 4) {
                return NavSatDetail.Ephemeris(
                    semiMajorAxisMeters = e1.sqrtA * e1.sqrtA,
                    eccentricity = e1.e,
                    inclinationDeg = e2.i0 * 180.0,
                    healthy = sat.galHealth?.let { it == 0 },
                    trusted = false,
                )
            }
            return NavSatDetail.Partial(pages, 4, trusted = false)
        }
        val clock = sat.clock
        val e2 = sat.eph2
        val e3 = sat.eph3
        val trusted = (clock != null && sat.clockTrusted) || (e2 != null && sat.eph2Trusted) || (e3 != null && sat.eph3Trusted)
        if (clock != null && e2 != null && e3 != null) {
            return NavSatDetail.Ephemeris(
                semiMajorAxisMeters = e2.sqrtA * e2.sqrtA,
                eccentricity = e2.e,
                inclinationDeg = e3.i0 * 180.0,
                healthy = clock.health == 0,
                trusted = trusted,
            )
        }
        return NavSatDetail.Partial(listOfNotNull(clock, e2, e3).size, 3, trusted)
    }

    private fun orderOf(constellation: Int): Int =
        NavTypes.ORDER.indexOf(constellation).let { if (it < 0) NavTypes.ORDER.size else it }

    companion object {
        /** 自己的校验一条都没过时，收到这么多条 GPS 子帧以后才信任芯片。 */
        const val TRUST_AFTER: Int = 20

        /** 「最近的电文」留几条。 */
        const val RECENT: Int = 5

        /** 卫星列表最多列几行。 */
        const val MAX_ROWS: Int = 40

        /** `GnssNavigationMessage.STATUS_PARITY_PASSED` / `STATUS_PARITY_REBUILT`。 */
        const val STATUS_PARITY_PASSED: Int = 1
        const val STATUS_PARITY_REBUILT: Int = 2
    }
}
