package dev.toolbox.feature.rtt

import dev.toolbox.core.source.wifi.RttFailure
import dev.toolbox.core.source.wifi.RttResultStatus
import dev.toolbox.core.source.wifi.RttRound
import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiRttMath
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState

/*
 * Wi-Fi RTT 测距页的界面状态和纯计算：每个接入点的测距记录、中位数、页面状态的选择、列表排序、读数格式。
 * 单元测试覆盖。
 */

/** 主读数取最近几次成功测量的中位数。 */
const val MEDIAN_COUNT = 9

/** 只取这么久以内的成功测量算中位数；更早的不算（人可能已经走开了）。 */
const val MEDIAN_WINDOW_MILLIS = 10_000L

/** 距离曲线画最近多久；每个接入点也只留这么久的测量。 */
const val HISTORY_WINDOW_MILLIS = 60_000L

/** 列表里最多列出几个不支持测距的接入点（支持的全列）。 */
const val UNSUPPORTED_SHOWN = 6

/** 一次成功的测量。时间是 `elapsedRealtime` 毫秒；距离、标准差是米。 */
data class RttSample(val timeMillis: Long, val distanceM: Double, val stdDevM: Double?, val rssiDbm: Int?)

/**
 * 一个接入点从按下「开始测距」以来的记录。
 *
 * @property samples 最近 [HISTORY_WINDOW_MILLIS] 以内成功的测量，按时间先后。
 * @property lastStatus 最近一轮的结果。
 * @property lastAttempted 最近一次成功那一轮里尝试的次数。
 * @property lastSuccessful 最近一次成功那一轮里成功的次数。
 * @property rounds 发给它的轮数；[okRounds] 其中成功的轮数。
 */
data class RttTrack(
    val bssid: String,
    val samples: List<RttSample> = emptyList(),
    val lastStatus: RttResultStatus? = null,
    val lastAttempted: Int? = null,
    val lastSuccessful: Int? = null,
    val rounds: Int = 0,
    val okRounds: Int = 0,
) {
    val latest: RttSample? get() = samples.lastOrNull()
}

/**
 * 按下「开始测距」以来的全部记录。
 *
 * @property lastRoundMillis 最近一轮结束的时间；还没有为 null。
 * @property lastFailure 最近一轮整轮失败的原因；最近一轮有结果时为 null。
 */
data class RttSession(
    val tracks: Map<String, RttTrack> = emptyMap(),
    val rounds: Int = 0,
    val lastRoundMillis: Long? = null,
    val lastFailure: RttFailure? = null,
) {
    /** 记下一轮。整轮失败时不动各接入点的记录（[RttFailure.NO_TARGETS] 除外：那一轮每个接入点都记一次「不在扫描结果里」）。 */
    operator fun plus(round: RttRound): RttSession {
        val now = round.finishedMillis
        val updated = tracks.toMutableMap()
        for (r in round.results) {
            val old = updated[r.bssid] ?: RttTrack(r.bssid)
            val success = r.status == RttResultStatus.SUCCESS && r.distanceMm != null
            val kept = old.samples.filter { now - it.timeMillis <= HISTORY_WINDOW_MILLIS }
            updated[r.bssid] = old.copy(
                samples = if (success) {
                    kept + RttSample(now, r.distanceMm / 1000.0, r.stdDevMm?.let { it / 1000.0 }, r.rssiDbm)
                } else {
                    kept
                },
                lastStatus = r.status,
                lastAttempted = if (success) r.attempted else old.lastAttempted,
                lastSuccessful = if (success) r.successful else old.lastSuccessful,
                rounds = old.rounds + 1,
                okRounds = old.okRounds + if (success) 1 else 0,
            )
        }
        return RttSession(updated, rounds + 1, now, round.failure)
    }
}

/** 中位数；空为 null。偶数个取中间两个的平均。 */
fun median(values: List<Double>): Double? {
    if (values.isEmpty()) return null
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
}

/** 稳定读数：[nowMillis] 往前 [MEDIAN_WINDOW_MILLIS] 以内、最近 [MEDIAN_COUNT] 次成功测量的中位数，和用了几次。 */
fun stableDistance(track: RttTrack?, nowMillis: Long): Pair<Double, Int>? {
    val recent = track?.samples.orEmpty()
        .filter { nowMillis - it.timeMillis <= MEDIAN_WINDOW_MILLIS }
        .takeLast(MEDIAN_COUNT)
    val m = median(recent.map { it.distanceM }) ?: return null
    return m to recent.size
}

/** 测不了的原因。null 是还在读取（扫描、可用状态都还没来）。 */
enum class RttBlock {
    /** 能测。 */
    NONE,

    /** 本机不支持 Wi-Fi RTT，或者没有 Wi-Fi。 */
    UNSUPPORTED,

    /** 权限没给全（含系统定位关着）：页面显示权限提示。 */
    NO_PERMISSION,
    WIFI_OFF,
    LOCATION_OFF,

    /** 系统说测距现在不可用（`isAvailable` 为 false），常见是开着热点。 */
    UNAVAILABLE,
}

/** 页面状态选哪一种：不支持 > 权限 > Wi-Fi 关 > 定位关 > 测距不可用 > 能测；还没收到扫描或可用状态时为 null。 */
fun rttBlock(supported: Boolean, permissionReady: Boolean, scanState: WifiScanState?, available: Boolean?): RttBlock? = when {
    !supported -> RttBlock.UNSUPPORTED
    !permissionReady || scanState == WifiScanState.NO_PERMISSION -> RttBlock.NO_PERMISSION
    scanState == WifiScanState.WIFI_OFF -> RttBlock.WIFI_OFF
    scanState == WifiScanState.LOCATION_OFF -> RttBlock.LOCATION_OFF
    available == false -> RttBlock.UNAVAILABLE
    scanState == null || available == null -> null
    else -> RttBlock.NONE
}

/** 列表里一个接入点最近的测距情况。 */
enum class RowRanging {
    /** 不在测（不支持，或者还没开始）。 */
    IDLE,

    /** 正在测、还没有结果。 */
    WAITING,

    /** 有稳定读数。 */
    OK,

    /** 最近一轮没测到。 */
    FAILED,

    /** 已经不在扫描结果里。 */
    GONE,
}

/**
 * 列表的一行。
 *
 * @property distanceM 稳定读数（中位数）；没有为 null。
 */
data class RttApRow(
    val bssid: String,
    val ssid: String?,
    val band: WifiBand?,
    val channel: Int?,
    val rssiDbm: Int,
    val supported: Boolean,
    val az: Boolean,
    val focused: Boolean,
    val ranging: RowRanging,
    val distanceM: Double? = null,
)

/** 曲线上的一个点：时间（`elapsedRealtime` 毫秒）和这一次的原始距离（米）。 */
data class RttPoint(val timeMillis: Long, val distanceM: Float)

/**
 * 主读数区（选中的那个接入点）。
 *
 * @property medianM 稳定读数：最近 [medianCount] 次（最多 [MEDIAN_COUNT] 次、[MEDIAN_WINDOW_MILLIS] 以内）的中位数。
 * @property latestM 最近一次的原始距离。
 * @property stdDevM 最近一次系统给的标准差。
 * @property attempted 最近一次成功那一轮尝试的次数；[successful] 其中成功的次数。
 */
data class RttFocus(
    val bssid: String,
    val ssid: String?,
    val medianM: Double? = null,
    val medianCount: Int = 0,
    val latestM: Double? = null,
    val stdDevM: Double? = null,
    val rssiDbm: Int? = null,
    val attempted: Int? = null,
    val successful: Int? = null,
    val rounds: Int = 0,
    val okRounds: Int = 0,
    val lastStatus: RttResultStatus? = null,
    val history: List<RttPoint> = emptyList(),
)

/**
 * Wi-Fi RTT 测距页的状态。纯数据，预览可以直接构造。
 *
 * @property block 能不能测；null 是还在读取。
 * @property running 「开始测距」按下了。
 * @property rows 支持的在前（按信号），不支持的在后，最多 [UNSUPPORTED_SHOWN] 个；[hiddenUnsupported] 是没列出的个数。
 * @property supportedCount 周围支持测距的接入点个数。
 * @property focus 主读数对应的接入点；没有支持的接入点时为 null。
 * @property failure 最近一轮整轮失败的原因。
 * @property maxPeers 一次最多同时测几个。
 */
data class WifiRttUiState(
    val block: RttBlock? = null,
    val running: Boolean = false,
    val rows: List<RttApRow> = emptyList(),
    val hiddenUnsupported: Int = 0,
    val supportedCount: Int = 0,
    val focus: RttFocus? = null,
    val failure: RttFailure? = null,
    val maxPeers: Int = 10,
    val resultAgeSeconds: Long? = null,
    val nextScanSeconds: Long? = null,
    val scanning: Boolean = false,
    val scanRefused: Boolean = false,
    val throttled: Boolean = true,
) {
    val ready: Boolean get() = block == RttBlock.NONE

    /** 「开始测距」可点：能测、周围有支持的接入点；正在测时一直可点（要能停）。 */
    val canToggle: Boolean get() = running || (ready && supportedCount > 0)

    /** 「重新扫描」可点：能扫描（权限、Wi-Fi、定位都到位）且没在扫描。 */
    val canRescan: Boolean get() = block != null && block != RttBlock.NO_PERMISSION && block != RttBlock.UNSUPPORTED &&
        block != RttBlock.WIFI_OFF && block != RttBlock.LOCATION_OFF && !scanning
}

/**
 * 主读数对应哪个接入点：用户点过、而且还在列表里就用它；否则是信号最强的支持测距的接入点。
 */
fun focusOf(aps: List<WifiAccessPoint>, choice: String?): String? {
    val supported = aps.filter { it.rangeable }
    return supported.firstOrNull { it.bssid == choice }?.bssid
        ?: supported.maxWithOrNull(compareBy<WifiAccessPoint> { it.rssiDbm }.thenByDescending { it.bssid })?.bssid
}

/** 列表顺序：支持的在前，各自按信号从强到弱，一样强按 BSSID（顺序稳定）。 */
fun orderedAps(aps: List<WifiAccessPoint>): List<WifiAccessPoint> = aps.sortedWith(
    compareByDescending<WifiAccessPoint> { it.rangeable }
        .thenByDescending { it.rssiDbm }
        .thenBy { it.bssid },
)

/**
 * 页面状态。
 *
 * @param scan 扫描快照；没有权限、还没收到为 null。
 * @param available `WifiRttManager.isAvailable`；还没收到为 null。
 * @param focusChoice 用户点选的接入点。
 */
fun buildRttState(
    supported: Boolean,
    permissionReady: Boolean,
    scan: WifiScanSnapshot?,
    available: Boolean?,
    running: Boolean,
    focusChoice: String?,
    session: RttSession,
    maxPeers: Int,
): WifiRttUiState {
    val block = rttBlock(supported, permissionReady, scan?.state, available)
    val scanReady = scan?.state == WifiScanState.READY
    val aps = if (scanReady) scan.accessPoints else emptyList()
    val focusBssid = focusOf(aps, focusChoice)
    val now = session.lastRoundMillis ?: 0L
    val ordered = orderedAps(aps)
    val supportedAps = ordered.filter { it.rangeable }
    val unsupported = ordered.filterNot { it.rangeable }
    val rangingNow = running && block == RttBlock.NONE
    val targets = if (rangingNow) WifiRttMath.targets(aps, focusBssid, maxPeers).toSet() else emptySet()
    fun row(ap: WifiAccessPoint): RttApRow {
        val track = session.tracks[ap.bssid]
        val stable = stableDistance(track, now)
        val ranging = when {
            !ap.rangeable -> RowRanging.IDLE
            stable != null -> RowRanging.OK
            track?.lastStatus == RttResultStatus.NOT_IN_SCAN -> RowRanging.GONE
            track?.lastStatus != null && track.lastStatus != RttResultStatus.SUCCESS -> RowRanging.FAILED
            ap.bssid in targets -> RowRanging.WAITING
            else -> RowRanging.IDLE
        }
        return RttApRow(
            bssid = ap.bssid,
            ssid = ap.ssid,
            band = ap.band,
            channel = ap.channel,
            rssiDbm = ap.rssiDbm,
            supported = ap.rangeable,
            az = ap.rtt80211az && !ap.rtt,
            focused = ap.bssid == focusBssid,
            ranging = ranging,
            distanceM = stable?.first,
        )
    }
    val focus = focusBssid?.let { b ->
        val ap = aps.first { it.bssid == b }
        val track = session.tracks[b]
        val stable = stableDistance(track, now)
        val latest = track?.latest
        RttFocus(
            bssid = b,
            ssid = ap.ssid,
            medianM = stable?.first,
            medianCount = stable?.second ?: 0,
            latestM = latest?.distanceM,
            stdDevM = latest?.stdDevM,
            rssiDbm = latest?.rssiDbm,
            attempted = track?.lastAttempted,
            successful = track?.lastSuccessful,
            rounds = track?.rounds ?: 0,
            okRounds = track?.okRounds ?: 0,
            lastStatus = track?.lastStatus,
            history = track?.samples.orEmpty().map { RttPoint(it.timeMillis, it.distanceM.toFloat()) },
        )
    }
    val nowNanos = scan?.timestampNanos
    val newest = scan?.newestResultNanos?.takeIf { scanReady }
    val next = scan?.status?.nextRequestMillis
    return WifiRttUiState(
        block = block,
        running = running,
        rows = supportedAps.map(::row) + unsupported.take(UNSUPPORTED_SHOWN).map(::row),
        hiddenUnsupported = (unsupported.size - UNSUPPORTED_SHOWN).coerceAtLeast(0),
        supportedCount = supportedAps.size,
        focus = focus,
        failure = session.lastFailure.takeIf { running },
        maxPeers = maxPeers,
        resultAgeSeconds = if (newest != null && nowNanos != null) ((nowNanos - newest) / 1_000_000_000L).coerceAtLeast(0L) else null,
        nextScanSeconds = if (next != null && nowNanos != null && scanReady) ceilSeconds(next - nowNanos / 1_000_000L) else null,
        scanning = scan?.status?.scanning == true,
        scanRefused = scan?.status?.refused == true,
        throttled = scan?.status?.throttleEnabled != false,
    )
}

/** 毫秒 → 秒，向上取整，不小于 0。 */
fun ceilSeconds(millis: Long): Long = if (millis <= 0L) 0L else (millis + 999L) / 1000L

// ── 读数格式 ──

/** 米，[decimals] 位小数，负号用「−」；非有限值为 null。 */
fun formatMeters(m: Double?, decimals: Int = 1): String? {
    if (m == null || !m.isFinite()) return null
    val s = "%.${decimals}f".format(java.util.Locale.ROOT, m)
    // −0.0 显示成 0.0
    return if (s.startsWith("-")) {
        val body = s.substring(1)
        if (body.all { it == '0' || it == '.' }) body else "−$body"
    } else {
        s
    }
}

/** 整数，负号用「−」。 */
fun signed(value: Int): String = if (value < 0) "−${-value}" else value.toString()
