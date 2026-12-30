package dev.toolbox.feature.wifisignal

import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiApSecurity
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiMath
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiScanMath
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState

/*
 * Wi-Fi 信号页的界面状态和纯计算（信道图、接入点列表、扫描状态文字要用的数）。单元测试覆盖。
 */

/**
 * 信道图里的一块：一个接入点占用的一段频率。
 *
 * @property from 左边缘在图上的位置（0–1）。
 * @property to 右边缘在图上的位置（0–1）。
 * @property height 高度（0–1），按 RSSI。
 * @property current 是当前连接（实心画）。
 */
data class ChannelBlock(val from: Float, val to: Float, val height: Float, val current: Boolean)

/** 信道图下面的一个刻度：信道号和它在图上的位置（0–1）。 */
data class ChannelTick(val channel: Int, val position: Float)

/**
 * 接入点列表的一行。
 *
 * @property ssid 网络名称；隐藏网络为 null（界面写「隐藏网络」）。
 */
data class ApRow(
    val bssid: String,
    val ssid: String?,
    val rssiDbm: Int,
    val band: WifiBand?,
    val channel: Int?,
    val security: WifiApSecurity,
    val current: Boolean,
)

/**
 * Wi-Fi 信号页的状态。纯数据，预览可以直接构造。
 *
 * 只放页面上写着的：读的时间、离下一次扫描还有几秒这类每次都变、又没有地方写的不放进来，放进来就永远和上一份不一样。
 *
 * @property present 本机有 Wi-Fi。
 * @property reading 当前连接；还没收到为 null。读的时间记成 0。
 * @property scanState 周围接入点的扫描状态；没有权限、还没收到为 null。
 * @property accessPoints 周围接入点：当前连接排第一，其余按信号从强到弱。
 * @property bands 信道图可选的频段（2.4 / 5 / 6 GHz 一直有，60 GHz 有接入点时才有）。
 * @property band 信道图现在画哪个频段。
 * @property chart 这个频段里每个接入点占的频率。
 * @property ticks 信道图下面的刻度。
 * @property continuous 正在连续扫描（「扫描周围」按下了）。
 * @property bestChannel 信道图选的频段里最空的信道（[channelAdvice]）；没有扫描结果、6 GHz、60 GHz 为 null。
 * @property detail 点开的那个热点的详情；在列表里为 null。
 */
data class WifiSignalUiState(
    val present: Boolean = true,
    val reading: WifiReading? = null,
    val scanState: WifiScanState? = null,
    val accessPoints: List<ApRow> = emptyList(),
    val bands: List<WifiBand> = DEFAULT_BANDS,
    val band: WifiBand = WifiBand.GHZ_2_4,
    val chart: List<ChannelBlock> = emptyList(),
    val ticks: List<ChannelTick> = chartTicks(WifiBand.GHZ_2_4),
    val continuous: Boolean = false,
    val bestChannel: String? = null,
    val detail: ApDetail? = null,
) {
    val connected: Boolean get() = reading?.link == WifiLink.CONNECTED
    val rssiDbm: Int? get() = reading?.rssiDbm?.takeIf { connected }
    val connectedBand: WifiBand? get() = reading?.frequencyMhz?.takeIf { connected }?.let(WifiMath::bandOf)

    /**
     * 「扫描周围」可点：扫描没被拦住（Wi-Fi、定位都开着，有权限；还没收到快照也算），或者正在连续扫描（要能停）。
     */
    val canToggleScan: Boolean
        get() = present && (continuous || scanState == null || scanState == WifiScanState.READY)

    /**
     * 和 [last] 一样的几块接着用 [last] 里的对象。当前连接的信号几秒变一次，周围热点并没有变：
     * 还是原来的对象，页面才认得出列表不用重排、信道图不用重画。
     */
    fun keeping(last: WifiSignalUiState?): WifiSignalUiState = if (last == null) {
        this
    } else {
        copy(
            accessPoints = if (last.accessPoints == accessPoints) last.accessPoints else accessPoints,
            bands = if (last.bands == bands) last.bands else bands,
            chart = if (last.chart == chart) last.chart else chart,
            ticks = if (last.ticks == ticks) last.ticks else ticks,
        )
    }
}

/** 信道图默认列出的频段。 */
val DEFAULT_BANDS = listOf(WifiBand.GHZ_2_4, WifiBand.GHZ_5, WifiBand.GHZ_6)

/** 信道图和列表强度条的高度：−95 dBm 是 0，−55 dBm 就是满格，平常的信号也撑得开图。 */
fun blockHeight(rssiDbm: Int): Float = ((rssiDbm + 95) / 40f).coerceIn(MIN_BLOCK_HEIGHT, 1f)

/** 再弱的接入点也画出一点高度，看得见。 */
const val MIN_BLOCK_HEIGHT = 0.06f

/** [band] 的刻度：信道号和位置。 */
fun chartTicks(band: WifiBand): List<ChannelTick> = WifiScanMath.chartTicks(band).mapNotNull { ch ->
    WifiScanMath.frequencyOf(band, ch)?.let { ChannelTick(ch, WifiScanMath.chartPosition(band, it)) }
}

/**
 * [band] 里每个接入点占的那段频率在图上的位置，强的在前（先画）、弱的在后，矮的不会被高的挡住。
 * 当前连接（[connectedBssid]）不在扫描结果里时用 [reading] 的频率和带宽补一块。超出图边缘的部分截掉，完全在外面的不画。
 */
fun channelBlocks(
    band: WifiBand,
    aps: List<WifiAccessPoint>,
    connectedBssid: String?,
    reading: WifiReading?,
): List<ChannelBlock> {
    val blocks = ArrayList<ChannelBlock>()
    fun addRanges(ranges: List<IntRange>, rssi: Int, current: Boolean) {
        for (r in ranges) {
            val from = WifiScanMath.chartPosition(band, r.first)
            val to = WifiScanMath.chartPosition(band, r.last)
            if (to > from) blocks += ChannelBlock(from, to, blockHeight(rssi), current)
        }
    }
    val current = connectedBssid?.lowercase()
    val inBand = aps.filter { it.band == band }
    val drawn = inBand.toMutableList()
    val freq = reading?.frequencyMhz
    val rssi = reading?.rssiDbm
    if (inBand.none { it.bssid == current } && reading?.link == WifiLink.CONNECTED && freq != null && rssi != null && WifiMath.bandOf(freq) == band) {
        drawn += WifiAccessPoint(bssid = current.orEmpty(), ssid = null, rssiDbm = rssi, frequencyMhz = freq, width = reading.channelWidth)
    }
    // 一样强时当前连接在前面
    for (ap in drawn.sortedWith(compareByDescending<WifiAccessPoint> { it.rssiDbm }.thenBy { it.bssid == current.orEmpty() })) {
        addRanges(WifiScanMath.occupiedRanges(ap), ap.rssiDbm, ap.bssid == current.orEmpty())
    }
    return blocks
}

/**
 * 信道图默认画哪个频段：用户选过就用选的；否则是当前连接的频段；没连接时取接入点最多的频段；都没有是 2.4 GHz。
 */
fun defaultBand(choice: WifiBand?, connectedBand: WifiBand?, aps: List<WifiAccessPoint>): WifiBand =
    choice ?: connectedBand ?: aps.groupingBy { it.band }.eachCount()
        .filterKeys { it != null }
        .maxByOrNull { it.value }?.key ?: WifiBand.GHZ_2_4

/** 可选的频段。60 GHz 有接入点时才列出。 */
fun bandOptions(aps: List<WifiAccessPoint>): List<WifiBand> =
    if (aps.any { it.band == WifiBand.GHZ_60 }) DEFAULT_BANDS + WifiBand.GHZ_60 else DEFAULT_BANDS

/** 接入点 → 一行。 */
fun apRow(ap: WifiAccessPoint, connectedBssid: String?): ApRow = ApRow(
    bssid = ap.bssid,
    ssid = ap.ssid,
    rssiDbm = ap.rssiDbm,
    band = ap.band,
    channel = ap.channel,
    security = ap.security,
    current = connectedBssid != null && ap.bssid.equals(connectedBssid, ignoreCase = true),
)

/**
 * 页面状态。
 *
 * @param scan 扫描快照；没有权限、还没收到为 null。
 * @param bandChoice 用户在信道图上选的频段；没选为 null。
 * @param selectedBssid 点开详情的热点；在列表里为 null。
 * @param lastDetail 上一份状态里的详情：选中的热点这次没扫到时接着显示它。
 * @param oui 厂商表。
 */
fun buildWifiState(
    present: Boolean,
    reading: WifiReading?,
    scan: WifiScanSnapshot?,
    continuous: Boolean,
    bandChoice: WifiBand?,
    selectedBssid: String? = null,
    lastDetail: ApDetail? = null,
    oui: OuiIndex? = null,
): WifiSignalUiState {
    if (!present) return WifiSignalUiState(present = false)
    val connected = reading?.link == WifiLink.CONNECTED
    val connectedBssid = reading?.bssid?.takeIf { connected }
    val ready = scan?.state == WifiScanState.READY
    val aps = if (ready) scan.accessPoints else emptyList()
    val connectedBand = reading?.frequencyMhz?.takeIf { connected }?.let(WifiMath::bandOf)
    val band = defaultBand(bandChoice, connectedBand, aps)
    return WifiSignalUiState(
        present = true,
        reading = reading?.copy(timestampNanos = 0L),
        scanState = scan?.state,
        accessPoints = WifiScanMath.ordered(aps, connectedBssid).map { apRow(it, connectedBssid) },
        bands = bandOptions(aps),
        band = band,
        chart = channelBlocks(band, aps, connectedBssid, reading),
        ticks = chartTicks(band),
        continuous = continuous,
        bestChannel = if (aps.isEmpty()) null else channelAdvice(band, aps, connectedBssid).firstOrNull()?.label,
        detail = detailFor(
            selectedBssid, aps, connectedBssid, oui, lastDetail,
            liveRssiDbm = reading?.rssiDbm?.takeIf { connected },
            nowNanos = scan?.timestampNanos,
        ),
    )
}
