package dev.toolbox.feature.wifisignal

import android.os.Build
import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiApSecurity
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiChannelWidth
import dev.toolbox.core.source.wifi.WifiGeneration
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiMath
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiScanMath
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState
import dev.toolbox.core.source.wifi.WifiScanStatus

/*
 * Wi-Fi 信号页的界面状态和纯计算（信道图、接入点列表、扫描状态文字要用的数）。单元测试覆盖。
 */

/** 主读数下面的「信号强 / 中等 / 弱」，阈值照设计稿：高于 −60 强，高于 −80 中等。 */
enum class WifiQuality { STRONG, MEDIUM, WEAK }

fun wifiQuality(rssiDbm: Int?): WifiQuality? = when {
    rssiDbm == null -> null
    rssiDbm > -60 -> WifiQuality.STRONG
    rssiDbm > -80 -> WifiQuality.MEDIUM
    else -> WifiQuality.WEAK
}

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
 * @property ageSeconds 这条结果比最新的一条旧多少秒；差得不多（[STALE_SECONDS] 以内）为 null，不显示。
 */
data class ApRow(
    val bssid: String,
    val ssid: String?,
    val rssiDbm: Int,
    val band: WifiBand?,
    val channel: Int?,
    val width: WifiChannelWidth?,
    val generation: WifiGeneration?,
    val security: WifiApSecurity,
    val rtt: Boolean,
    val current: Boolean,
    val ageSeconds: Long? = null,
)

/** 选频段的一项：频段和这个频段里有几个接入点。 */
data class BandOption(val band: WifiBand, val count: Int)

/**
 * Wi-Fi 信号页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有 Wi-Fi。
 * @property reading 当前连接；还没收到为 null。
 * @property scanState 周围接入点的扫描状态；没有权限、还没收到为 null。
 * @property accessPoints 周围接入点：当前连接排第一，其余按信号从强到弱。
 * @property bands 信道图可选的频段（2.4 / 5 / 6 GHz 一直有，60 GHz 有接入点时才有）。
 * @property band 信道图现在画哪个频段。
 * @property chart 这个频段里每个接入点占的频率。
 * @property ticks 信道图下面的刻度。
 * @property resultAgeSeconds 最新一条扫描结果是几秒前的；没有结果为 null。
 * @property continuous 正在连续扫描（「扫描周围」按下了）。
 * @property status 主动扫描的情况。
 * @property nextScanSeconds 还要几秒才能请求下一次扫描；不打算再请求为 null，0 表示马上。
 * @property widthMhz 当前连接的带宽：连接信息里没有时用扫描结果里同一个 BSSID 的。
 * @property advice 信道图选的频段的信道建议；没有扫描结果、6 GHz、60 GHz 为 null。
 * @property detail 点开的那个热点的详情；在列表里为 null。
 */
data class WifiSignalUiState(
    val present: Boolean = true,
    val reading: WifiReading? = null,
    val scanState: WifiScanState? = null,
    val accessPoints: List<ApRow> = emptyList(),
    val bands: List<BandOption> = DEFAULT_BANDS.map { BandOption(it, 0) },
    val band: WifiBand = WifiBand.GHZ_2_4,
    val chart: List<ChannelBlock> = emptyList(),
    val ticks: List<ChannelTick> = chartTicks(WifiBand.GHZ_2_4),
    val resultAgeSeconds: Long? = null,
    val continuous: Boolean = false,
    val status: WifiScanStatus? = null,
    val nextScanSeconds: Long? = null,
    val width: WifiChannelWidth? = null,
    val advice: ChannelAdvice? = null,
    val detail: ApDetail? = null,
) {
    val connected: Boolean get() = reading?.link == WifiLink.CONNECTED
    val rssiDbm: Int? get() = reading?.rssiDbm?.takeIf { connected }
    val quality: WifiQuality? get() = wifiQuality(rssiDbm)
    val connectedBand: WifiBand? get() = reading?.frequencyMhz?.takeIf { connected }?.let(WifiMath::bandOf)

    /** 系统的扫描次数限制开着（Android 10 问不到，按开着算）。 */
    val throttled: Boolean get() = status?.throttleEnabled != false

    /**
     * 「扫描周围」可点：扫描没被拦住（Wi-Fi、定位都开着，有权限；还没收到快照也算），或者正在连续扫描（要能停）。
     */
    val canToggleScan: Boolean
        get() = present && (continuous || scanState == null || scanState == WifiScanState.READY)
}

/** 信道图默认列出的频段。 */
val DEFAULT_BANDS = listOf(WifiBand.GHZ_2_4, WifiBand.GHZ_5, WifiBand.GHZ_6)

/** 结果比最新的一条旧这么多秒以上，行里标出「x 秒前」。 */
const val STALE_SECONDS = 30L

/** 信道图高度：−95 dBm 是 0，−45 dBm 是满格（设计稿的比例）。 */
fun blockHeight(rssiDbm: Int): Float = ((rssiDbm + 95) / 50f).coerceIn(MIN_BLOCK_HEIGHT, 1f)

/** 再弱的接入点也画出一点高度，看得见。 */
const val MIN_BLOCK_HEIGHT = 0.06f

/** [band] 的刻度：信道号和位置。 */
fun chartTicks(band: WifiBand): List<ChannelTick> {
    val range = WifiScanMath.chartRange(band)
    val span = (range.last - range.first).toFloat()
    return WifiScanMath.chartTicks(band).mapNotNull { ch ->
        WifiScanMath.frequencyOf(band, ch)?.let { ChannelTick(ch, (it - range.first) / span) }
    }
}

/**
 * [band] 里每个接入点占的那段频率在图上的位置。当前连接（[connectedBssid]）实心、画在最后（压在上面）；
 * 当前连接不在扫描结果里时用 [reading] 的频率和带宽补一块。超出图边缘的部分截掉，完全在外面的不画。
 */
fun channelBlocks(
    band: WifiBand,
    aps: List<WifiAccessPoint>,
    connectedBssid: String?,
    reading: WifiReading?,
): List<ChannelBlock> {
    val range = WifiScanMath.chartRange(band)
    val span = (range.last - range.first).toFloat()
    val blocks = ArrayList<ChannelBlock>()
    fun addRanges(ranges: List<IntRange>, rssi: Int, current: Boolean) {
        for (r in ranges) {
            val from = ((r.first - range.first) / span).coerceIn(0f, 1f)
            val to = ((r.last - range.first) / span).coerceIn(0f, 1f)
            if (to > from) blocks += ChannelBlock(from, to, blockHeight(rssi), current)
        }
    }
    val current = connectedBssid?.lowercase()
    var currentDrawn = false
    val inBand = aps.filter { it.band == band }
    // 弱的先画，强的、当前连接后画
    for (ap in inBand.sortedWith(compareBy<WifiAccessPoint> { it.bssid == current }.thenBy { it.rssiDbm })) {
        val isCurrent = ap.bssid == current
        currentDrawn = currentDrawn || isCurrent
        addRanges(WifiScanMath.occupiedRanges(ap), ap.rssiDbm, isCurrent)
    }
    val freq = reading?.frequencyMhz
    val rssi = reading?.rssiDbm
    if (!currentDrawn && reading?.link == WifiLink.CONNECTED && freq != null && rssi != null && WifiMath.bandOf(freq) == band) {
        val ap = WifiAccessPoint(bssid = current.orEmpty(), ssid = null, rssiDbm = rssi, frequencyMhz = freq, width = reading.channelWidth)
        addRanges(WifiScanMath.occupiedRanges(ap), rssi, true)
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

/** 可选的频段和每个频段的接入点数。60 GHz 有接入点时才列出。 */
fun bandOptions(aps: List<WifiAccessPoint>): List<BandOption> {
    val counts = aps.groupingBy { it.band }.eachCount()
    val bands = DEFAULT_BANDS + listOfNotNull(WifiBand.GHZ_60.takeIf { (counts[it] ?: 0) > 0 })
    return bands.map { BandOption(it, counts[it] ?: 0) }
}

/** 接入点 → 一行。[newestNanos] 是列表里最新一条结果的时间，用来算这条旧了多少。 */
fun apRow(ap: WifiAccessPoint, connectedBssid: String?, newestNanos: Long?): ApRow {
    val age = newestNanos?.let { (it - ap.lastSeenNanos) / 1_000_000_000L }?.takeIf { it >= STALE_SECONDS }
    return ApRow(
        bssid = ap.bssid,
        ssid = ap.ssid,
        rssiDbm = ap.rssiDbm,
        band = ap.band,
        channel = ap.channel,
        width = ap.width,
        generation = ap.generation,
        security = ap.security,
        rtt = ap.rtt,
        current = connectedBssid != null && ap.bssid.equals(connectedBssid, ignoreCase = true),
        ageSeconds = age,
    )
}

/**
 * 页面状态。
 *
 * @param scan 扫描快照；没有权限、还没收到为 null。
 * @param bandChoice 用户在信道图上选的频段；没选为 null。
 * @param selectedBssid 点开详情的热点；在列表里为 null。
 * @param lastDetail 上一份状态里的详情：选中的热点这次没扫到时接着显示它。
 * @param oui 厂商表。
 * @param sdkInt 系统版本（`Build.VERSION.SDK_INT`）；默认值只给预览和测试用。
 */
fun buildWifiState(
    present: Boolean,
    reading: WifiReading?,
    scan: WifiScanSnapshot?,
    continuous: Boolean,
    bandChoice: WifiBand?,
    selectedBssid: String? = null,
    lastDetail: ApDetail? = null,
    oui: OuiIndex = OuiIndex.EMPTY,
    sdkInt: Int = Build.VERSION_CODES.R,
): WifiSignalUiState {
    if (!present) return WifiSignalUiState(present = false)
    val connected = reading?.link == WifiLink.CONNECTED
    val connectedBssid = reading?.bssid?.takeIf { connected }
    val ready = scan?.state == WifiScanState.READY
    val aps = if (ready) scan.accessPoints else emptyList()
    val connectedBand = reading?.frequencyMhz?.takeIf { connected }?.let(WifiMath::bandOf)
    val band = defaultBand(bandChoice, connectedBand, aps)
    val newest = scan?.newestResultNanos?.takeIf { ready }
    val nowNanos = scan?.timestampNanos
    val nowMillis = nowNanos?.div(1_000_000L)
    val next = scan?.status?.nextRequestMillis
    val currentAp = connectedBssid?.let { b -> aps.firstOrNull { it.bssid.equals(b, ignoreCase = true) } }
    return WifiSignalUiState(
        present = true,
        reading = reading,
        scanState = scan?.state,
        accessPoints = WifiScanMath.ordered(aps, connectedBssid).map { apRow(it, connectedBssid, newest) },
        bands = bandOptions(aps),
        band = band,
        chart = channelBlocks(band, aps, connectedBssid, reading),
        ticks = chartTicks(band),
        resultAgeSeconds = if (newest != null && nowNanos != null) ((nowNanos - newest) / 1_000_000_000L).coerceAtLeast(0L) else null,
        continuous = continuous,
        status = scan?.status,
        nextScanSeconds = if (next != null && nowMillis != null && ready) ceilSeconds(next - nowMillis) else null,
        width = reading?.channelWidth?.takeIf { connected } ?: currentAp?.width,
        advice = if (aps.isEmpty()) null else channelAdvice(band, aps, connectedBssid),
        detail = detailFor(
            selectedBssid, aps, connectedBssid, oui, sdkInt, lastDetail,
            liveRssiDbm = reading?.rssiDbm?.takeIf { connected },
            nowNanos = nowNanos,
        ),
    )
}

/** 毫秒 → 秒，向上取整，不小于 0。 */
fun ceilSeconds(millis: Long): Long = if (millis <= 0L) 0L else (millis + 999L) / 1000L

/** 整数 dBm，负号用「−」。 */
fun signed(value: Int): String = if (value < 0) "−${-value}" else value.toString()
