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
 * @property width 当前连接的带宽：连接信息里没有时用扫描结果里同一个 BSSID 的。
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
    val continuous: Boolean = false,
    val width: WifiChannelWidth? = null,
    val advice: ChannelAdvice? = null,
    val detail: ApDetail? = null,
) {
    val connected: Boolean get() = reading?.link == WifiLink.CONNECTED
    val rssiDbm: Int? get() = reading?.rssiDbm?.takeIf { connected }
    val quality: WifiQuality? get() = wifiQuality(rssiDbm)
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

/** 结果比最新的一条旧这么多秒以上，行里标出「x 秒前」。 */
const val STALE_SECONDS = 30L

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
    fun add(center: Int, half: Int, rssi: Int, current: Boolean) {
        val from = WifiScanMath.chartPosition(band, center - half)
        val to = WifiScanMath.chartPosition(band, center + half)
        if (to > from) blocks += ChannelBlock(from, to, blockHeight(rssi), current)
    }
    val current = connectedBssid?.lowercase()
    val drawn = ArrayList<WifiAccessPoint>()
    var includesCurrent = false
    for (ap in aps) {
        if (ap.band != band) continue
        drawn.add(ap)
        if (ap.bssid == current) includesCurrent = true
    }
    val freq = reading?.frequencyMhz
    val rssi = reading?.rssiDbm
    if (!includesCurrent && reading?.link == WifiLink.CONNECTED && freq != null && rssi != null && WifiMath.bandOf(freq) == band) {
        drawn += WifiAccessPoint(bssid = current.orEmpty(), ssid = null, rssiDbm = rssi, frequencyMhz = freq, width = reading.channelWidth)
    }
    // 一样强时当前连接最后画，盖在其他块之上。其余保持扫描时的顺序。
    drawn.sortWith { a, b ->
        if (a.rssiDbm != b.rssiDbm) b.rssiDbm.compareTo(a.rssiDbm)
        else (a.bssid == current.orEmpty()).compareTo(b.bssid == current.orEmpty())
    }
    for (ap in drawn) {
        val half = WifiScanMath.segmentMhz(ap.width) / 2
        val active = ap.bssid == current.orEmpty()
        add(ap.centerMhz, half, ap.rssiDbm, active)
        ap.centerMhz2?.let { add(it, half, ap.rssiDbm, active) }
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
    oui: OuiIndex? = null,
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
    val currentAp = connectedBssid?.let { b -> aps.firstOrNull { it.bssid.equals(b, ignoreCase = true) } }
    return WifiSignalUiState(
        present = true,
        reading = reading?.copy(timestampNanos = 0L),
        scanState = scan?.state,
        accessPoints = WifiScanMath.ordered(aps, connectedBssid).map { apRow(it, connectedBssid, newest) },
        bands = bandOptions(aps),
        band = band,
        chart = channelBlocks(band, aps, connectedBssid, reading),
        ticks = chartTicks(band),
        continuous = continuous,
        width = reading?.channelWidth?.takeIf { connected } ?: currentAp?.width,
        advice = if (aps.isEmpty()) null else channelAdvice(band, aps, connectedBssid),
        detail = detailFor(
            selectedBssid, aps, connectedBssid, oui, sdkInt, lastDetail,
            liveRssiDbm = reading?.rssiDbm?.takeIf { connected },
            nowNanos = scan?.timestampNanos,
        ),
    )
}

/**
 * 每个信号页独享，在合成状态的单个协程中使用。扫描源收到新结果时换整份列表。
 * 同一份列表的时间跳动或连接信号改变时，仍更新详情的年龄和实时信号。
 * 连接热点缺席时，信道图要从实时读数补一块，信号变化就得重算。
 */
internal class WifiPage {
    private var last: WifiSignalUiState? = null
    private var previous: WifiScanSnapshot? = null
    private var choice: WifiBand? = null
    private var includesCurrent = false
    private var table: OuiIndex? = null
    private var version = 0

    fun show(
        reading: WifiReading?, scan: WifiScanSnapshot?, continuous: Boolean, band: WifiBand?, selected: String?,
        oui: OuiIndex?, sdk: Int,
    ): WifiSignalUiState {
        val prior = last
        val old = prior?.reading
        val ready = scan?.state == WifiScanState.READY
        val same = prior != null && previous?.accessPoints === scan?.accessPoints &&
            prior.scanState == scan?.state && previous?.newestResultNanos == scan?.newestResultNanos &&
            choice == band && old?.link == reading?.link && old?.bssid == reading?.bssid &&
            old?.frequencyMhz == reading?.frequencyMhz && old?.channelWidth == reading?.channelWidth &&
            (includesCurrent || old?.rssiDbm == reading?.rssiDbm)
        val next = if (same) {
            val aps = if (ready) scan.accessPoints else emptyList()
            val detail = prior.detail
            val live = reading?.rssiDbm?.takeIf { prior.connected }
            val nextDetail = if (detail != null && table === oui && version == sdk &&
                detail.ap.bssid.equals(selected, ignoreCase = true)
            ) {
                detail.copy(
                    liveRssiDbm = live?.takeIf { detail.status == ApDetailStatus.CONNECTED },
                    ageSeconds = scanAgeSeconds(detail.ap, scan?.timestampNanos),
                )
            } else {
                detailFor(selected, aps, old?.bssid?.takeIf { prior.connected }, oui, sdk, detail, live, scan?.timestampNanos)
            }
            prior.copy(
                reading = reading?.takeIf { it.timestampNanos == 0L } ?: reading?.copy(timestampNanos = 0L),
                continuous = continuous,
                detail = nextDetail,
            )
        } else {
            val result = buildWifiState(true, reading, scan, continuous, band, selected, prior?.detail, oui, sdk).keeping(prior)
            val current = reading?.bssid?.lowercase()
            includesCurrent = ready && current != null && scan.accessPoints.any { it.band == result.band && it.bssid == current }
            result
        }
        last = next
        previous = scan
        table = oui
        version = sdk
        choice = band
        return next
    }
}

/** 整数 dBm，负号用「−」。 */
fun signed(value: Int): String = if (value < 0) "−${-value}" else value.toString()
