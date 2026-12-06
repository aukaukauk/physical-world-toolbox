package dev.toolbox.core.source.cellular

/** 一路无线接入技术。 */
enum class CellRat { NR, LTE, WCDMA, TDSCDMA, GSM, CDMA }

/** 页面上写的「制式」。LTE 锚点加 NR 是 5G NSA，只有 NR 是 5G SA。 */
enum class CellMode { NR_SA, NR_NSA, LTE, WCDMA, TDSCDMA, GSM, CDMA }

/** 蜂窝的大状态。界面据此决定显示读数还是空状态。 */
enum class CellState {
    /** 飞行模式开着。 */
    AIRPLANE,

    /** 没有可用的 SIM 卡。 */
    NO_SIM,

    /** 有卡、射频开着，但没有连上网络（无服务、仅限紧急呼叫）。 */
    NO_SERVICE,

    /** 连着网络，或者至少收得到有效的信号强度。 */
    IN_SERVICE,
}

/**
 * 一路信号的强度，无效值已经去掉（null）。
 *
 * @property power 主读数，dBm：LTE 是 RSRP、NR 是 SS-RSRP、WCDMA / TD-SCDMA 是 RSCP、GSM / CDMA 是 RSSI。
 * @property quality 信号质量，dB：LTE 是 RSRQ、NR 是 SS-RSRQ、WCDMA 是 Ec/No；其余没有。
 * @property sinr 信噪比，dB：LTE 是 RSSNR、NR 是 SS-SINR；其余没有。
 * @property timingAdvance 时间提前量的原始值（LTE 0–1282、NR 0–3846、GSM 0–219），一档代表多远随制式不同；
 *   只有和基站有连接时才报，多数时候为 null。
 * @property cqi 信道质量指示 CQI（0–15，越大越好）：LTE 的 `getCqi()`，NR 取 CSI 报告（[CellularMath.cqiOf]）。
 */
data class CellSignal(
    val rat: CellRat,
    val power: Int?,
    val quality: Int? = null,
    val sinr: Int? = null,
    val timingAdvance: Int? = null,
    val cqi: Int? = null,
)

/**
 * 一个小区的身份（`CellInfo` 里的 `CellIdentity*`），无效值已经去掉。
 *
 * @property bands 系统报告的频段号（Android 11 起有，可能为空）。
 * @property pci LTE / NR 的 PCI，WCDMA 的 PSC，GSM 的 BSIC，TD-SCDMA 的 CPID。
 * @property channel LTE 的 EARFCN、NR 的 NR-ARFCN、WCDMA / TD-SCDMA 的 UARFCN、GSM 的 ARFCN。
 * @property bandwidthKhz 小区带宽（只有 LTE 报告）。
 * @property cellId 小区标识：LTE 的 ECI（28 位）、NR 的 NCI（36 位）、WCDMA / TD-SCDMA / GSM 的 CID。
 *   多数手机只给已注册的小区报告，邻区为 null。
 * @property areaCode LTE / NR 的 TAC，WCDMA / TD-SCDMA / GSM 的 LAC。
 * @property mcc 移动国家码（三位数字），没有报告为 null。
 * @property mnc 移动网络码（两位或三位数字，保留前导 0），没有报告为 null。
 * @property signal 这个小区自己的信号强度（`CellInfo*.getCellSignalStrength()`）。
 * @property connection 系统报告的服务关系（`CellInfo.getCellConnectionStatus()`）；不报告的机型为 null。
 */
data class CellIdentityInfo(
    val rat: CellRat,
    val registered: Boolean,
    val bands: List<Int> = emptyList(),
    val pci: Int? = null,
    val channel: Int? = null,
    val bandwidthKhz: Int? = null,
    val cellId: Long? = null,
    val areaCode: Int? = null,
    val mcc: String? = null,
    val mnc: String? = null,
    val signal: CellSignal? = null,
    val connection: CellConnection? = null,
)

/** 小区和本机的服务关系（`CellInfo.CONNECTION_*`）。 */
enum class CellConnection {
    /** 主服务小区（LTE / NR 的 PCell）。 */
    PRIMARY,

    /** 辅服务小区：载波聚合的 SCell，或 5G NSA 里的 NR 小区。 */
    SECONDARY,

    /** 只是测到了，没有用它服务（邻区）。 */
    NONE,
}

/**
 * 蜂窝读数的换算、无效值处理和制式判断。纯函数，单元测试覆盖。
 *
 * 系统用 `CellInfo.UNAVAILABLE`（[Int.MAX_VALUE]）表示「没有」，有的机型还会给出范围外的数（0、正数、−1）。
 * 这里一律按 3GPP / Android 文档里的有效范围过滤，范围外的当作没有，界面显示「—」。
 */
object CellularMath {

    /** `CellInfo.UNAVAILABLE`。 */
    const val UNAVAILABLE = Int.MAX_VALUE

    val LTE_RSRP = -140..-43
    val LTE_RSRQ = -34..3
    val LTE_RSSNR = -20..30
    val NR_SS_RSRP = -156..-31
    val NR_SS_RSRQ = -43..20
    val NR_SS_SINR = -23..40
    val WCDMA_RSCP = -120..-24
    val WCDMA_EC_NO = -24..1
    val TDSCDMA_RSCP = -120..-24
    val GSM_RSSI = -113..-51
    val CDMA_RSSI = -120..-1

    val LTE_PCI = 0..503
    val NR_PCI = 0..1007
    val WCDMA_PSC = 0..511
    val GSM_BSIC = 0..63
    val TDSCDMA_CPID = 0..127
    val EARFCN = 0..262_143
    val NR_ARFCN = 0..3_279_165
    val UARFCN = 0..16_383
    val GSM_ARFCN = 0..65_535
    val TDSCDMA_UARFCN = 0..65_535
    val LTE_BANDWIDTH_KHZ = 1_400..20_000

    /** 时间提前量（档位）、CQI、载波带宽（`ServiceState.getCellBandwidths()`，NR 最宽 400 MHz）的有效范围。 */
    val LTE_TA = 0..1282
    val NR_TA = 0..3846
    val GSM_TA = 0..219
    val CQI = 0..15
    val CELL_BANDWIDTH_KHZ = 1_400..400_000

    /** 小区标识、位置区码的有效范围（3GPP 规定的位数）。 */
    val LTE_ECI = 0L..268_435_455L
    val NR_NCI = 0L..68_719_476_735L
    val UTRAN_CID = 0L..268_435_455L
    val GSM_CID = 0L..65_535L
    val LTE_TAC = 0..65_535
    val NR_TAC = 0..16_777_215
    val LAC = 0..65_535

    /** `CellInfo.UNAVAILABLE_LONG`。 */
    const val UNAVAILABLE_LONG = Long.MAX_VALUE

    /** `CellInfo.CONNECTION_*`。 */
    const val CONNECTION_NONE = 0
    const val CONNECTION_PRIMARY_SERVING = 1
    const val CONNECTION_SECONDARY_SERVING = 2

    /** `SubscriptionManager.INVALID_SUBSCRIPTION_ID`。 */
    const val INVALID_SUBSCRIPTION_ID = -1

    /**
     * 移动数据用哪张卡：按优先顺序给出的几个订阅号里第一个有效的（和 `SubscriptionManager.isValidSubscriptionId`
     * 一样，大于 −1 才算）；没有为 [INVALID_SUBSCRIPTION_ID]。null 表示这一项拿不到（系统版本没有这个接口）。
     */
    fun dataSubscription(candidates: List<Int?>): Int =
        candidates.firstOrNull { it != null && it > INVALID_SUBSCRIPTION_ID } ?: INVALID_SUBSCRIPTION_ID

    /** 在 [range] 里才算有效。 */
    fun valid(value: Int, range: IntRange): Int? = value.takeIf { it != UNAVAILABLE && it in range }

    /** 64 位的小区标识在 [range] 里才算有效。 */
    fun valid(value: Long, range: LongRange): Long? =
        value.takeIf { it != UNAVAILABLE_LONG && it != UNAVAILABLE.toLong() && it in range }

    /** MCC / MNC：只认全是数字的（MCC 三位，MNC 两到三位）。系统给 null 或空串表示没有。 */
    fun plmnPart(value: String?, lengths: IntRange): String? =
        value?.trim()?.takeIf { it.length in lengths && it.all(Char::isDigit) }

    /**
     * NR 的 CSI 报告（`getCsiCqiReport()`）→ 一个 CQI：只有一项时是宽带 CQI，多项时是各子带的，取中位数
     * （偶数个取靠下的那个，不造出报告里没有的值）。范围外的值先去掉；剩下为空时为 null。
     */
    fun cqiOf(report: List<Int>): Int? {
        val valid = report.filter { it in CQI }.sorted()
        if (valid.isEmpty()) return null
        return valid[(valid.size - 1) / 2]
    }

    /** `TelephonyDisplayInfo` 的回调登记失败时是哪种原因：系统要「电话」权限，或者别的错。 */
    fun displayFailure(error: Throwable): CellDisplayUnavailable =
        if (error is SecurityException) CellDisplayUnavailable.NEEDS_PHONE_PERMISSION else CellDisplayUnavailable.FAILED

    /** `CellInfo.getCellConnectionStatus()` → [CellConnection]；「未知」为 null。 */
    fun connectionOf(status: Int): CellConnection? = when (status) {
        CONNECTION_PRIMARY_SERVING -> CellConnection.PRIMARY
        CONNECTION_SECONDARY_SERVING -> CellConnection.SECONDARY
        CONNECTION_NONE -> CellConnection.NONE
        else -> null
    }

    /** 首选哪一路做主读数：LTE（NSA 的锚点，和它的小区身份对得上）> NR > WCDMA > TD-SCDMA > GSM > CDMA。 */
    private val PREFERENCE = listOf(CellRat.LTE, CellRat.NR, CellRat.WCDMA, CellRat.TDSCDMA, CellRat.GSM, CellRat.CDMA)

    /**
     * 主读数用哪一路：有有效主读数的里面按 [PREFERENCE] 选；都没有时按同样的顺序选一路（质量等其他值可能还有）。
     * NSA 时选 LTE：注册的小区是 LTE 锚点，频段、PCI、EARFCN 都是它的，主读数和它们来自同一个小区。
     */
    fun primary(signals: List<CellSignal>): CellSignal? {
        fun rank(s: CellSignal) = PREFERENCE.indexOf(s.rat)
        return signals.filter { it.power != null }.minByOrNull(::rank) ?: signals.minByOrNull(::rank)
    }

    /** 制式：同时有 LTE 和 NR 是 5G NSA；只有 NR 是 5G SA；其余按主读数那一路。 */
    fun modeOf(signals: List<CellSignal>): CellMode? {
        val rats = signals.mapTo(HashSet()) { it.rat }
        return when {
            CellRat.NR in rats && CellRat.LTE in rats -> CellMode.NR_NSA
            CellRat.NR in rats -> CellMode.NR_SA
            else -> when (primary(signals)?.rat) {
                CellRat.LTE -> CellMode.LTE
                CellRat.WCDMA -> CellMode.WCDMA
                CellRat.TDSCDMA -> CellMode.TDSCDMA
                CellRat.GSM -> CellMode.GSM
                CellRat.CDMA -> CellMode.CDMA
                CellRat.NR, null -> null
            }
        }
    }

    /** `ServiceState.STATE_*`。 */
    const val SERVICE_IN = 0
    const val SERVICE_OUT = 1
    const val SERVICE_EMERGENCY_ONLY = 2
    const val SERVICE_POWER_OFF = 3

    /**
     * 大状态。飞行模式优先；然后是没有 SIM；收得到有效信号就算在服务中；
     * 系统明确说不在服务中（无服务、仅紧急呼叫、射频关闭）才是无服务。
     * 还什么都不知道（刚订阅、回调还没来）时返回 null，界面照常画版式、读数写「—」。
     *
     * @param simUsable 有一张可用的卡（有有效的订阅，或者卡的状态是「就绪」）。
     * @param simKnown 卡的状态是确定的（不是「未知」：开机过程中、刚插拔时是未知）。
     * @param serviceState `ServiceState.getState()`；还没收到为 null。
     */
    fun stateOf(
        airplane: Boolean,
        simUsable: Boolean,
        simKnown: Boolean,
        serviceState: Int?,
        signals: List<CellSignal>,
    ): CellState? = when {
        airplane -> CellState.AIRPLANE
        !simUsable && simKnown -> CellState.NO_SIM
        signals.any { it.power != null } -> CellState.IN_SERVICE
        serviceState == SERVICE_IN -> CellState.IN_SERVICE
        serviceState == SERVICE_OUT || serviceState == SERVICE_EMERGENCY_ONLY || serviceState == SERVICE_POWER_OFF ->
            CellState.NO_SERVICE
        else -> null
    }

    /** [CellularReading.signalsNanos] 不知道多旧时用的值：离现在足够远，「多新才算」的判断一律不成立，相减也不会溢出。 */
    const val SIGNAL_TIME_UNKNOWN = Long.MIN_VALUE / 2

    /**
     * 一份信号（`SignalStrength`）是什么时候报上来的（`elapsedRealtimeNanos` 基准）。
     *
     * 系统缓存着最近一份：`getSignalStrength()` 读到的、登记回调时系统立即重放的，都可能是几分钟前的。
     * Android 11 起信号自带系统收到它时打的时间戳（`getTimestampMillis()`，`elapsedRealtime` 基准，复制、跨进程都保留），
     * 照它算，比现在还晚的按现在。Android 10 没有时间戳：缓存里来的（[cached]）不知道多旧，其余是刚变了才报的，按现在。
     *
     * @param stampMillis 信号自带的时间戳；Android 10 为 null，0 当作没有。
     * @param cached 这份是从缓存里来的（第一次读、登记后系统重放的那一次），不是刚变了才报的。
     */
    fun signalNanos(stampMillis: Long?, cached: Boolean, nowNanos: Long): Long = when {
        stampMillis != null && stampMillis > 0L -> minOf(stampMillis * 1_000_000L, nowNanos)
        cached -> SIGNAL_TIME_UNKNOWN
        else -> nowNanos
    }

    /**
     * 拼一条读数。不在服务中时不带信号（不把断网前的最后一个值当成现在的）。
     *
     * @param slotIndex 卡槽，从 0 起；不知道为 null。
     * @param cellBandwidthsKhz 服务状态里报的各载波带宽（kHz）；范围外的去掉。
     * @param signalsNanos [signals] 拿到的时间；默认和读数同时。
     */
    fun reading(
        state: CellState?,
        signals: List<CellSignal>,
        slotIndex: Int?,
        timestampNanos: Long,
        cellBandwidthsKhz: List<Int> = emptyList(),
        signalsNanos: Long = timestampNanos,
    ): CellularReading {
        val live = state == CellState.IN_SERVICE || state == null
        val shown = if (live) signals else emptyList()
        return CellularReading(
            state = state,
            mode = modeOf(shown),
            primary = primary(shown),
            slotIndex = slotIndex?.takeIf { it >= 0 },
            timestampNanos = timestampNanos,
            signals = shown,
            cellBandwidthsKhz = if (live) cellBandwidthsKhz.filter { it in CELL_BANDWIDTH_KHZ } else emptyList(),
            signalsNanos = signalsNanos,
        )
    }

    // ── 小区身份 ──

    /**
     * 服务小区：已注册的小区里和主读数同一制式的那个（NSA 时是 LTE 锚点）；没有同制式的就取第一个已注册的。
     * 一个都没注册（无服务时只看得到周围的小区）返回 null。
     */
    fun servingCell(cells: List<CellIdentityInfo>, rat: CellRat?): CellIdentityInfo? {
        val registered = cells.filter { it.registered }
        return registered.firstOrNull { it.rat == rat } ?: registered.firstOrNull()
    }

    /** 邻区个数：没有注册的小区（各制式都算）。 */
    fun neighborCount(cells: List<CellIdentityInfo>): Int = cells.count { !it.registered }

    /**
     * 频段文字：LTE「B3」、NR「n78」。系统报告了频段就用它（可能有几个，用「/」连起来）；
     * LTE 没报告时按 EARFCN 推（[lteBandOf]）；其余制式不推，返回 null。
     */
    fun bandLabel(cell: CellIdentityInfo): String? {
        val prefix = when (cell.rat) {
            CellRat.LTE -> "B"
            CellRat.NR -> "n"
            else -> return null
        }
        val bands = cell.bands.filter { it > 0 }.distinct()
        if (bands.isNotEmpty()) return bands.joinToString("/") { prefix + it }
        if (cell.rat != CellRat.LTE) return null
        return cell.channel?.let(::lteBandOf)?.let { prefix + it }
    }

    /**
     * EARFCN（下行）→ LTE 频段号，按 3GPP TS 36.101 的下行 EARFCN 表。表外返回 null。
     */
    fun lteBandOf(earfcn: Int): Int? = LTE_DL_EARFCN.firstOrNull { earfcn in it.second }?.first

    /** （频段号，下行 EARFCN 范围），3GPP TS 36.101 表 5.7.3-1。 */
    private val LTE_DL_EARFCN: List<Pair<Int, IntRange>> = listOf(
        1 to 0..599,
        2 to 600..1199,
        3 to 1200..1949,
        4 to 1950..2399,
        5 to 2400..2649,
        6 to 2650..2749,
        7 to 2750..3449,
        8 to 3450..3799,
        9 to 3800..4149,
        10 to 4150..4749,
        11 to 4750..4949,
        12 to 5010..5179,
        13 to 5180..5279,
        14 to 5280..5379,
        17 to 5730..5849,
        18 to 5850..5999,
        19 to 6000..6149,
        20 to 6150..6449,
        21 to 6450..6599,
        22 to 6600..7399,
        23 to 7500..7699,
        24 to 7700..8039,
        25 to 8040..8689,
        26 to 8690..9039,
        27 to 9040..9209,
        28 to 9210..9659,
        29 to 9660..9769,
        30 to 9770..9869,
        31 to 9870..9919,
        32 to 9920..10_359,
        33 to 36_000..36_199,
        34 to 36_200..36_349,
        35 to 36_350..36_949,
        36 to 36_950..37_549,
        37 to 37_550..37_749,
        38 to 37_750..38_249,
        39 to 38_250..38_649,
        40 to 38_650..39_649,
        41 to 39_650..41_589,
        42 to 41_590..43_589,
        43 to 43_590..45_589,
        44 to 45_590..46_589,
        45 to 46_590..46_789,
        46 to 46_790..54_539,
        47 to 54_540..55_239,
        48 to 55_240..56_739,
        49 to 56_740..58_239,
        50 to 58_240..59_089,
        51 to 59_090..59_139,
        52 to 59_140..60_139,
        53 to 60_140..60_254,
        65 to 65_536..66_435,
        66 to 66_436..67_335,
        67 to 67_336..67_535,
        68 to 67_536..67_835,
        69 to 67_836..68_335,
        70 to 68_336..68_585,
        71 to 68_586..68_935,
        72 to 68_936..68_985,
        73 to 68_986..69_035,
        74 to 69_036..69_465,
        75 to 69_466..70_315,
        76 to 70_316..70_365,
        85 to 70_366..70_545,
        87 to 70_546..70_595,
        88 to 70_596..70_645,
    )

    /** 带宽 kHz → 「MHz」前面的数字：1400 →「1.4」，20000 →「20」。无效为 null。 */
    fun bandwidthMhz(khz: Int?): String? {
        val v = khz?.let { valid(it, LTE_BANDWIDTH_KHZ) } ?: return null
        return if (v % 1000 == 0) (v / 1000).toString() else "${v / 1000}.${(v % 1000) / 100}"
    }
}
