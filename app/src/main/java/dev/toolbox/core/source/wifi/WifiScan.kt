package dev.toolbox.core.source.wifi

import dev.toolbox.core.source.Reading

/*
 * 周围接入点（Wi-Fi 扫描结果）的数据和纯计算：网络名、加密方式、占用的频率范围、主动扫描的次数安排。
 * 不碰 Android 的类，单元测试覆盖。Android 那一侧在 WifiSource.scans。
 */

/**
 * 扫描结果里的加密方式。和 [WifiSecurity] 不同：这是从扫描结果的能力字符串（`ScanResult.capabilities`，
 * 形如「[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]」）解析出来的，各版本都有；过渡模式（同时接受 WPA2 和 WPA3）单独一项。
 */
enum class WifiApSecurity {
    OPEN,
    OWE,
    WEP,

    /** WPA / WPA2 个人（预共享密钥）。 */
    WPA_PSK,

    /** WPA2 / WPA3 过渡模式（PSK 和 SAE 都接受）。 */
    WPA2_WPA3,
    WPA3_SAE,

    /** WPA / WPA2 / WPA3 企业（802.1X）。 */
    EAP,

    /** WPA3 企业 192 位（Suite B）。 */
    WPA3_EAP_192,
    WAPI_PSK,
    WAPI_CERT,

    /** 加密了，但认不出是哪种（以后新加的认证方式）。 */
    OTHER,
}

/**
 * 周围的一个接入点（一次扫描结果）。
 *
 * @property bssid 接入点的 MAC 地址（小写）。
 * @property ssid 网络名称；隐藏网络（不广播名称）为 null。
 * @property centerMhz 整个信道（含绑定的信道）的中心频率；系统没给时等于 [frequencyMhz]。
 * @property centerMhz2 80+80 MHz 的第二段的中心频率，其余为 null。
 * @property width 带宽；系统没给时为 null，按 20 MHz 画。
 * @property generation 代际（Android 11 起有）。
 * @property rtt 支持 802.11mc 测距（Wi-Fi RTT）。
 * @property lastSeenNanos 最近一次扫到它的时间（`elapsedRealtimeNanos` 基准）。
 * @property rtt80211az 支持 802.11az 非触发式测距（Android 15 起系统才报；更早的系统一直是 false）。
 *   Wi-Fi RTT 测距页把它和 [rtt] 一样当作「能测」；别的页面不看它。
 * @property beacon 从信息元素里解析出来的国家码、负载、WPS 型号等（Android 11 起有；更早的系统为 null）。
 * @property mldAddress Wi-Fi 7 多链路设备的地址（Android 13 起系统才报；不是多链路为 null）。
 */
data class WifiAccessPoint(
    val bssid: String,
    val ssid: String?,
    val rssiDbm: Int,
    val frequencyMhz: Int,
    val centerMhz: Int = frequencyMhz,
    val centerMhz2: Int? = null,
    val width: WifiChannelWidth? = null,
    val generation: WifiGeneration? = null,
    val security: WifiApSecurity = WifiApSecurity.OPEN,
    val rtt: Boolean = false,
    val lastSeenNanos: Long = 0L,
    val rtt80211az: Boolean = false,
    val beacon: WifiBeacon? = null,
    val mldAddress: String? = null,
) {
    val hidden: Boolean get() = ssid == null

    /** 能用 Wi-Fi RTT 测距（802.11mc 或 802.11az）。 */
    val rangeable: Boolean get() = rtt || rtt80211az
    val band: WifiBand? get() = WifiMath.bandOf(frequencyMhz)
    val channel: Int? get() = WifiMath.channelOf(frequencyMhz)
}

/** 能不能扫描。 */
enum class WifiScanState {
    READY,

    /** Wi-Fi 关着。 */
    WIFI_OFF,

    /** 系统定位开关关着：系统不给扫描结果。 */
    LOCATION_OFF,

    /** 没有精确位置权限。 */
    NO_PERMISSION,
}

/**
 * 主动扫描的情况。时间都是 `elapsedRealtime` 毫秒。
 *
 * @property lastRequestMillis 本应用最近一次请求扫描的时间。
 * @property nextRequestMillis 按次数限制，下一次最早什么时候能请求；不打算再请求（不是连续扫描、结果也够新）时为 null。
 * @property refused 最近一次请求被系统拒绝（`startScan` 返回 false，或者扫描结果广播说没有更新）。多半是到了次数限制。
 * @property scanning 已经请求、结果还没回来。
 * @property throttleEnabled 系统的扫描次数限制开着（Android 11 起才问得到；Android 10 为 null，按开着算）。
 */
data class WifiScanStatus(
    val lastRequestMillis: Long? = null,
    val nextRequestMillis: Long? = null,
    val refused: Boolean = false,
    val scanning: Boolean = false,
    val throttleEnabled: Boolean? = null,
)

/**
 * 一份周围接入点的快照，每秒一份。
 *
 * @property accessPoints 按信号从强到弱。不是 [WifiScanState.READY] 时为空。
 * @property newestResultNanos 列表里最新一条结果的时间（`elapsedRealtimeNanos`）；没有结果为 null。
 */
data class WifiScanSnapshot(
    val state: WifiScanState,
    val accessPoints: List<WifiAccessPoint>,
    val newestResultNanos: Long?,
    val status: WifiScanStatus,
    override val timestampNanos: Long,
) : Reading

/**
 * 主动扫描的次数安排。Android 9 起系统限制前台应用每 2 分钟最多 4 次 `startScan`，超过的直接返回 false，
 * 扫描结果也不更新（开发者选项「WLAN 扫描调节」可以关掉这个限制，Android 11 起 `isScanThrottleEnabled` 能问到）。
 *
 * 这里在请求之前先算好什么时候可以请求，不去撞限制：
 * - 限制开着：[windowMillis] 内最多 [maxScans] 次，相邻两次至少隔 [spacingMillis]，被拒之后至少等 [retryMillis]。
 *   默认的 122 秒比系统的 120 秒多留 2 秒余量；4 次平均分开，大约每 30 秒一次。
 * - 限制关着：只要相邻两次隔 [unthrottledSpacingMillis]。
 *
 * 整个应用共用一份（扫描次数是按应用算的）。线程安全。
 */
class WifiScanPlanner(
    private val maxScans: Int = MAX_SCANS,
    private val windowMillis: Long = WINDOW_MILLIS,
    private val spacingMillis: Long = SPACING_MILLIS,
    private val retryMillis: Long = RETRY_MILLIS,
    private val unthrottledSpacingMillis: Long = UNTHROTTLED_SPACING_MILLIS,
) {
    private val requests = ArrayDeque<Long>()
    private var refusedAt: Long? = null

    /** 最近一次请求的时间。 */
    @get:Synchronized
    val lastRequestMillis: Long? get() = requests.lastOrNull()

    /** 最近一次请求被拒绝了（之后还没有成功的请求）。 */
    @get:Synchronized
    val refused: Boolean get() = refusedAt != null

    /** 最早什么时候可以请求下一次（可能早于 [nowMillis]，表示现在就可以）。 */
    @Synchronized
    fun nextAllowedMillis(nowMillis: Long, throttled: Boolean): Long {
        prune(nowMillis)
        val last = requests.lastOrNull()
        if (!throttled) return last?.plus(unthrottledSpacingMillis) ?: nowMillis
        var next = nowMillis
        if (last != null) next = maxOf(next, last + spacingMillis)
        if (requests.size >= maxScans) next = maxOf(next, requests.elementAt(requests.size - maxScans) + windowMillis)
        refusedAt?.let { next = maxOf(next, it + retryMillis) }
        return next
    }

    /** 现在可以请求吗。 */
    fun canRequest(nowMillis: Long, throttled: Boolean): Boolean = nextAllowedMillis(nowMillis, throttled) <= nowMillis

    /** 记下一次请求，[accepted] 是系统有没有接受（`startScan` 的返回值）。 */
    @Synchronized
    fun record(nowMillis: Long, accepted: Boolean) {
        prune(nowMillis)
        requests.addLast(nowMillis)
        refusedAt = if (accepted) null else nowMillis
    }

    /** 请求之后系统说结果没有更新（扫描失败或被限制）。 */
    @Synchronized
    fun refusedLater(nowMillis: Long) {
        refusedAt = nowMillis
    }

    private fun prune(nowMillis: Long) {
        while (requests.isNotEmpty() && nowMillis - requests.first() >= windowMillis) requests.removeFirst()
    }

    companion object {
        const val MAX_SCANS = 4
        const val WINDOW_MILLIS = 122_000L
        const val SPACING_MILLIS = 30_000L
        const val RETRY_MILLIS = 30_000L
        const val UNTHROTTLED_SPACING_MILLIS = 10_000L

        /** 进入页面时，最新的结果比这个旧才主动扫一次；系统自己也会定期扫描，够新就不浪费次数。 */
        const val FRESH_MILLIS = 20_000L
    }
}

/** 扫描结果的纯计算。 */
object WifiScanMath {

    /**
     * 扫描结果的 SSID → 网络名称。隐藏网络系统给空串（有的机型是一串 0 字节），返回 null。
     * 扫描结果里的 SSID 不带引号；万一带了也去掉。
     */
    fun ssidOf(raw: String?): String? = WifiMath.ssidOf(raw)

    /**
     * 能力字符串 → 加密方式。按方括号拆开，逐项看认证方式：
     * WAPI > Suite B 企业 > 企业 > SAE（同时有 PSK 是过渡模式）> PSK > OWE > WEP；
     * 都没有、又有 RSN / WPA 项的算 [WifiApSecurity.OTHER]，什么都没有的是开放网络。
     * OWE 过渡模式里那个开放的 BSS 带「OWE_TRANSITION」，它本身不加密，算开放。
     */
    fun securityOf(capabilities: String?): WifiApSecurity {
        val items = capabilities.orEmpty().split('[', ']').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        val rsn = items.filter { it.startsWith("RSN") || it.startsWith("WPA") }
        fun any(token: String) = rsn.any { token in it }
        return when {
            items.any { it.startsWith("WAPI-PSK") } -> WifiApSecurity.WAPI_PSK
            items.any { it.startsWith("WAPI-CERT") } -> WifiApSecurity.WAPI_CERT
            any("EAP_SUITE_B") -> WifiApSecurity.WPA3_EAP_192
            any("EAP") -> WifiApSecurity.EAP
            any("SAE") -> if (any("PSK")) WifiApSecurity.WPA2_WPA3 else WifiApSecurity.WPA3_SAE
            any("PSK") -> WifiApSecurity.WPA_PSK
            rsn.any { "OWE" in it && "OWE_TRANSITION" !in it } -> WifiApSecurity.OWE
            items.any { it.startsWith("WEP") } -> WifiApSecurity.WEP
            rsn.isNotEmpty() && rsn.any { !it.contains("OWE_TRANSITION") } -> WifiApSecurity.OTHER
            else -> WifiApSecurity.OPEN
        }
    }

    /** 带宽（MHz）；不知道按 20 MHz。80+80 每一段是 80。 */
    fun segmentMhz(width: WifiChannelWidth?): Int = when (width) {
        null, WifiChannelWidth.MHZ_20 -> 20
        WifiChannelWidth.MHZ_40 -> 40
        WifiChannelWidth.MHZ_80, WifiChannelWidth.MHZ_80_PLUS_80 -> 80
        WifiChannelWidth.MHZ_160 -> 160
        WifiChannelWidth.MHZ_320 -> 320
    }

    /**
     * 中心频率：`ScanResult.centerFreq0` 是整个绑定信道的中心，20 MHz 时系统常给 0 或者等于主信道频率。
     * 0、负数、离主信道太远（超过带宽的一半）的都不可信，退回主信道频率。
     */
    fun centerOf(frequencyMhz: Int, centerFreq0: Int, width: WifiChannelWidth?): Int {
        if (centerFreq0 <= 0) return frequencyMhz
        val half = segmentMhz(width) / 2
        return if (kotlin.math.abs(centerFreq0 - frequencyMhz) <= half) centerFreq0 else frequencyMhz
    }

    /** 80+80 的第二段中心频率；其余带宽或者系统没给为 null。 */
    fun secondCenterOf(centerFreq1: Int, width: WifiChannelWidth?): Int? =
        centerFreq1.takeIf { width == WifiChannelWidth.MHZ_80_PLUS_80 && it > 0 }

    /** 一个接入点占用的频率范围（MHz），80+80 是两段。 */
    fun occupiedRanges(ap: WifiAccessPoint): List<IntRange> {
        val half = segmentMhz(ap.width) / 2
        val first = (ap.centerMhz - half)..(ap.centerMhz + half)
        val second = ap.centerMhz2?.let { (it - half)..(it + half) }
        return if (second == null) listOf(first) else listOf(first, second)
    }

    private val ranges24 = listOf(2400..2495)
    private val ranges5 = java.util.Collections.unmodifiableList(listOf(5170..5330, 5490..5730, 5735..5895))
    private val ranges6 = listOf(5925..7125)
    private val ranges60 = listOf(57_240..70_200)

    /** 信道图每个频段画哪几段频率（MHz），从低到高。5 GHz 的信道分成三段，中间没有信道。 */
    fun chartRanges(band: WifiBand): List<IntRange> = when (band) {
        WifiBand.GHZ_2_4 -> ranges24
        WifiBand.GHZ_5 -> ranges5
        WifiBand.GHZ_6 -> ranges6
        WifiBand.GHZ_60 -> ranges60
    }

    /**
     * 频率在信道图上的横向位置（0–1），超出两头的贴边。
     * 各段按同一个比例画，段和段之间的空档最多占 [CHART_GAP_MHZ] 那么宽，省下的宽度留给有信道的地方。
     */
    fun chartPosition(band: WifiBand, frequencyMhz: Int): Float {
        // 5 GHz 有两处空档，同一频率在一张图上反复用到。整数 MHz 的 726 个位置只算一遍。
        if (band == WifiBand.GHZ_5 && frequencyMhz in fiveStart..fiveEnd) return fivePositions[frequencyMhz - fiveStart]
        return position(chartRanges(band), frequencyMhz)
    }

    private val fiveStart = ranges5.first().first
    private val fiveEnd = ranges5.last().last
    private val fivePositions by lazy {
        FloatArray(fiveEnd - fiveStart + 1) { position(ranges5, it + fiveStart) }
    }

    private fun position(ranges: List<IntRange>, frequencyMhz: Int): Float {
        var x = 0f
        var at = 0f
        for (i in ranges.indices) {
            val r = ranges[i]
            if (i > 0) {
                val gap = r.first - ranges[i - 1].last
                val drawn = minOf(gap, CHART_GAP_MHZ).toFloat()
                at += drawn * ((frequencyMhz - ranges[i - 1].last) / gap.toFloat()).coerceIn(0f, 1f)
                x += drawn
            }
            at += (frequencyMhz - r.first).coerceIn(0, r.last - r.first)
            x += r.last - r.first
        }
        return at / x
    }

    /** 信道图上一段空档最多画多宽（MHz）。 */
    private const val CHART_GAP_MHZ = 16

    /** 信道图下面标哪几个信道号。 */
    fun chartTicks(band: WifiBand): List<Int> = when (band) {
        WifiBand.GHZ_2_4 -> listOf(1, 6, 11, 13)
        WifiBand.GHZ_5 -> listOf(36, 52, 100, 124, 149, 165)
        WifiBand.GHZ_6 -> listOf(1, 65, 129, 193, 233)
        WifiBand.GHZ_60 -> listOf(1, 2, 3, 4, 5, 6)
    }

    /** 信道号 → 频率（MHz）。和 [WifiMath.channelOf] 相反；这个频段里没有这个信道为 null。 */
    fun frequencyOf(band: WifiBand, channel: Int): Int? = when (band) {
        WifiBand.GHZ_2_4 -> when (channel) {
            14 -> 2484
            in 1..13 -> 2407 + 5 * channel
            else -> null
        }
        WifiBand.GHZ_5 -> (5000 + 5 * channel).takeIf { channel in 32..177 }
        WifiBand.GHZ_6 -> when (channel) {
            2 -> 5935
            in 1..233 -> 5950 + 5 * channel
            else -> null
        }
        WifiBand.GHZ_60 -> (58_320 + 2160 * (channel - 1)).takeIf { channel in 1..6 }
    }

    /**
     * 接入点列表的顺序：当前连接的排第一，其余按信号从强到弱，一样强按 BSSID（顺序稳定，列表不会无故跳）。
     */
    fun ordered(aps: Collection<WifiAccessPoint>, connectedBssid: String?): List<WifiAccessPoint> {
        val current = connectedBssid?.lowercase()
        return aps.sortedWith { a, b ->
            val left = a.bssid == current
            val right = b.bssid == current
            when {
                left != right -> if (left) -1 else 1
                a.rssiDbm != b.rssiDbm -> b.rssiDbm.compareTo(a.rssiDbm)
                else -> a.bssid.compareTo(b.bssid)
            }
        }
    }

    /** 同一个 BSSID 出现多次（系统偶尔会给重复的）时留最新的那条。 */
    fun dedupe(aps: List<WifiAccessPoint>): List<WifiAccessPoint> {
        if (aps.isEmpty()) return emptyList()
        // 保留地址第一次出现的次序。时间相同也取第一条，与分组后 maxBy 的规则一致。
        val newest = LinkedHashMap<String, WifiAccessPoint>(aps.size + aps.size / 3 + 1)
        for (ap in aps) {
            val old = newest[ap.bssid]
            if (old == null || ap.lastSeenNanos > old.lastSeenNanos) newest[ap.bssid] = ap
        }
        return newest.values.toList()
    }
}
