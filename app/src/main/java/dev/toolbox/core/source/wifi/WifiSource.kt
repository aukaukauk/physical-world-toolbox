package dev.toolbox.core.source.wifi

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.DataSource
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SourceInfo
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * 当前 Wi-Fi 连接的一次读数。没有连上时只有 [link]，其余都是 null。
 *
 * @property rssiDbm 信号强度；系统给的是无效值时为 null。
 * @property generation 代际；Android 10 拿不到。
 * @property security 加密方式；Android 11 及以下拿不到。
 * @property channelWidth 信道带宽，只有扫描结果里有：已经有精确位置权限且定位开着时才有，否则为 null。
 * @property ssid 网络名称（去掉了引号）。没有精确位置权限时系统不给（`<unknown ssid>`），为 null。
 * @property bssid 接入点的 MAC 地址（小写）。没有精确位置权限时系统给占位地址，为 null。
 */
data class WifiReading(
    val link: WifiLink,
    val rssiDbm: Int? = null,
    val frequencyMhz: Int? = null,
    val linkSpeedMbps: Int? = null,
    val generation: WifiGeneration? = null,
    val security: WifiSecurity? = null,
    val channelWidth: WifiChannelWidth? = null,
    override val timestampNanos: Long,
    val ssid: String? = null,
    val bssid: String? = null,
) : Reading {
    /** 由频率推出的信道号。 */
    val channel: Int? get() = frequencyMhz?.let(WifiMath::channelOf)
}

/** Wi-Fi 数据源没有型号、厂商可报（系统不提供网卡型号）。 */
data class WifiSourceInfo(override val name: String = "", override val vendor: String = "") : SourceInfo

/**
 * Wi-Fi 数据源：当前连接的 RSSI、频率、协商速率、代际、加密方式，不需要运行时权限
 * （清单里的 `ACCESS_WIFI_STATE`、`ACCESS_NETWORK_STATE` 是安装时就给的普通权限）。
 *
 * - 连上 / 断开：`ConnectivityManager` 的网络回调（只看 Wi-Fi 传输），一有变化立即重读一次。
 * - 数值：每 [POLL_MILLIS] 读一次 `WifiManager.getConnectionInfo()`。系统自己大约每 3 秒更新一次 RSSI，
 *   但只在信号格数变化时才发广播、才更新网络回调里的 `WifiInfo`，所以 RSSI 只能这样轮询；
 *   这个方法在 Android 12 起标为过时，但没有别的不要权限、又能拿到逐次 RSSI 的办法，仍然可用。
 * - 带宽：`WifiInfo` 里没有，只能在扫描结果（`getScanResults`，读系统缓存，不触发扫描）里按 BSSID 找。
 *   这要精确位置权限和定位开关：已经有时顺带读（最多每 [WIDTH_REFRESH_MILLIS] 一次），没有就是 null。
 *   这里从不申请权限。
 * - 没有订阅者或 app 不在前台时注销回调、停止轮询（[shareWhileForeground]）。
 * - 周围的接入点另外走 [scans]（要精确位置权限，并且会主动请求扫描）。
 *
 * 日志标签 `WifiSource` 打印每次注册和注销。
 */
class WifiSource(
    context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) : DataSource<WifiReading> {
    override val key: SourceKey = DataSourceId.WIFI.key
    override val id = DataSourceId.WIFI
    override val info: WifiSourceInfo = WifiSourceInfo()

    private val app = context.applicationContext

    // 数据源在应用启动时就建好，系统服务等真的有人订阅了再取
    private val wifi: WifiManager? by lazy { app.getSystemService(WifiManager::class.java) }
    private val connectivity: ConnectivityManager? by lazy { app.getSystemService(ConnectivityManager::class.java) }
    private val foregroundState = foreground

    /** 主动扫描的次数安排，整个应用共用一份：系统的「2 分钟 4 次」是按应用算的，页面进出多少次都算在一起。 */
    private val planner = WifiScanPlanner()

    override val readings: SharedFlow<WifiReading> = callbackFlow {
        val wm = wifi
        if (wm == null) {
            Log.i(TAG, "没有 WifiManager，不注册")
            close()
            return@callbackFlow
        }
        // 网络回调在系统的线程上来，这里只记下有哪些 Wi-Fi 网络，并叫醒轮询立即重读
        val networks = ConcurrentHashMap.newKeySet<Network>()
        val kick = Channel<Unit>(Channel.CONFLATED)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                networks.add(network)
                kick.trySend(Unit)
            }

            override fun onLost(network: Network) {
                networks.remove(network)
                kick.trySend(Unit)
            }
        }
        val cm = connectivity
        val registered = cm != null && try {
            cm.registerNetworkCallback(wifiRequest(), callback)
            true
        } catch (e: RuntimeException) {
            // 系统限制每个 app 的回调个数，超了会抛异常；没有回调也能靠轮询工作
            Log.w(TAG, "网络回调注册失败", e)
            false
        }
        Log.i(TAG, "register")
        val width = WidthLookup(wm)
        val poller = launch {
            while (isActive) {
                trySend(read(wm, networks.isNotEmpty(), width))
                withTimeoutOrNull(POLL_MILLIS) { kick.receive() }
            }
        }
        awaitClose {
            poller.cancel()
            if (registered) runCatching { cm.unregisterNetworkCallback(callback) }
            Log.i(TAG, "unregister")
        }
    }
        // 系统服务的调用都是跨进程的，放在 IO 线程上
        .flowOn(Dispatchers.IO)
        .shareWhileForeground(foreground, scope)

    /**
     * 现在用不了的原因：Wi-Fi 关着、没连上；连着时为 null。立刻问一次系统，只有一两次跨进程调用，可以在主线程上。
     * 页面第一帧用它定版式，等第一条读数来了再换的话整页会跳一下。
     */
    @Suppress("DEPRECATION") // 没有别的不要权限的办法，见类说明
    fun blockedNow(): WifiReading? {
        val wm = wifi ?: return null
        val enabled = runCatching { wm.isWifiEnabled }.getOrDefault(false)
        val connected = enabled && runCatching { wm.connectionInfo?.supplicantState }.getOrNull() == SupplicantState.COMPLETED
        if (connected) return null
        return WifiReading(if (enabled) WifiLink.DISCONNECTED else WifiLink.OFF, timestampNanos = SystemClock.elapsedRealtimeNanos())
    }

    /**
     * 周围的接入点（扫描结果），每秒一份快照。要精确位置权限和系统定位开关；Wi-Fi 关着时没有结果。
     *
     * - 结果：`getScanResults()` 读系统缓存（系统自己也会定期扫描，别的应用请求的扫描结果也在里面）。
     *   注册 `SCAN_RESULTS_AVAILABLE_ACTION` 广播，有新结果立即重读；另外每 [RESULTS_REFRESH_MILLIS] 重读一次。
     * - 主动扫描（`startScan`）按 [WifiScanPlanner] 安排，不去撞系统的次数限制：
     *   进入时最新结果比 [WifiScanPlanner.FRESH_MILLIS] 旧就扫一次；[continuous] 为 true 时在限额内一直扫
     *   （限制开着时大约每 30 秒一次，关着时每 10 秒一次）。
     * - 冷流：每个收集者各自一份；app 不在前台时注销广播、停止扫描，回到前台再开始。
     *
     * @param continuous 要不要连续主动扫描（页面上的「扫描周围」）。
     */
    fun scans(continuous: Flow<Boolean>): Flow<WifiScanSnapshot> = scans(continuous, emptyFlow())

    /**
     * 同 [scans]，另外接受「重新扫描」：[rescans] 每发一次，就在次数限制允许的最早时刻请求一次主动扫描
     * （不管现有结果新不新；已经在扫描时不重复请求）。还没轮到时快照的 [WifiScanStatus.nextRequestMillis] 是预计时刻。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun scans(continuous: Flow<Boolean>, rescans: Flow<Unit>): Flow<WifiScanSnapshot> =
        foregroundState.flatMapLatest { inForeground -> if (inForeground) scanSession(continuous, rescans) else emptyFlow() }

    /** 扫描里发生的事：模式切换、扫描结果广播、重新扫描。都交给同一个循环处理，状态不用加锁。 */
    private sealed interface ScanEvent {
        data class Mode(val continuous: Boolean) : ScanEvent
        data class Results(val updated: Boolean) : ScanEvent
        data object Rescan : ScanEvent
    }

    @SuppressLint("MissingPermission") // 每轮先查精确位置权限；SecurityException 另外接住
    private fun scanSession(continuous: Flow<Boolean>, rescans: Flow<Unit>): Flow<WifiScanSnapshot> = callbackFlow {
        val wm = wifi
        if (wm == null) {
            Log.i(TAG, "没有 WifiManager，不扫描")
            close()
            return@callbackFlow
        }
        val events = Channel<ScanEvent>(Channel.UNLIMITED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                events.trySend(ScanEvent.Results(intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)))
            }
        }
        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val modes = launch { continuous.collect { events.trySend(ScanEvent.Mode(it)) } }
        val rescanEvents = launch { rescans.collect { events.trySend(ScanEvent.Rescan) } }
        Log.i(TAG, "scan results register")

        val loop = launch {
            var continuousOn = false
            var initialWanted = true
            // 「重新扫描」按过、还没请求出去。和 initialWanted 不同：结果够新也不取消
            var rescanWanted = false
            var pendingSince: Long? = null
            var results: List<WifiAccessPoint> = emptyList()
            var readAt = Long.MIN_VALUE / 2
            while (isActive) {
                val event = withTimeoutOrNull(SCAN_TICK_MILLIS) { events.receive() }
                val nowMillis = SystemClock.elapsedRealtime()
                val nowNanos = SystemClock.elapsedRealtimeNanos()
                var mustRead = false
                when (event) {
                    is ScanEvent.Mode -> continuousOn = event.continuous
                    ScanEvent.Rescan -> rescanWanted = pendingSince == null
                    is ScanEvent.Results -> {
                        mustRead = true
                        if (pendingSince != null) {
                            if (!event.updated) planner.refusedLater(nowMillis)
                            pendingSince = null
                        }
                    }
                    null -> Unit
                }
                // 结果广播一直没来（系统有时不发）：别一直显示「正在扫描」
                if (pendingSince != null && nowMillis - pendingSince > PENDING_TIMEOUT_MILLIS) pendingSince = null

                val throttle = throttleEnabled(wm)
                val state = scanState(wm)
                if (state != WifiScanState.READY) {
                    results = emptyList()
                    readAt = Long.MIN_VALUE / 2
                    val status = status(continuousOn, initialWanted || rescanWanted, pendingSince, throttle, nowMillis)
                    trySend(WifiScanSnapshot(state, emptyList(), null, status, nowNanos))
                    continue
                }
                if (mustRead || nowMillis - readAt >= RESULTS_REFRESH_MILLIS) {
                    results = readResults(wm)
                    readAt = nowMillis
                }
                val newest = results.maxOfOrNull { it.lastSeenNanos }
                if (newest != null && (nowNanos - newest) / 1_000_000L <= WifiScanPlanner.FRESH_MILLIS) initialWanted = false

                val wanted = continuousOn || initialWanted || rescanWanted
                if (wanted && pendingSince == null && planner.canRequest(nowMillis, throttle != false)) {
                    val accepted = requestScan(wm)
                    planner.record(nowMillis, accepted)
                    if (accepted) pendingSince = nowMillis
                    initialWanted = false
                    rescanWanted = false
                }
                trySend(
                    WifiScanSnapshot(
                        state = WifiScanState.READY,
                        accessPoints = results,
                        newestResultNanos = newest,
                        status = status(continuousOn, initialWanted || rescanWanted, pendingSince, throttle, nowMillis),
                        timestampNanos = nowNanos,
                    ),
                )
            }
        }
        awaitClose {
            loop.cancel()
            modes.cancel()
            rescanEvents.cancel()
            runCatching { app.unregisterReceiver(receiver) }
            Log.i(TAG, "scan results unregister")
        }
    }.flowOn(Dispatchers.IO)

    private fun status(
        continuousOn: Boolean,
        initialWanted: Boolean,
        pendingSince: Long?,
        throttle: Boolean?,
        nowMillis: Long,
    ) = WifiScanStatus(
        lastRequestMillis = planner.lastRequestMillis,
        nextRequestMillis = if (continuousOn || initialWanted) planner.nextAllowedMillis(nowMillis, throttle != false) else null,
        refused = planner.refused,
        scanning = pendingSince != null,
        throttleEnabled = throttle,
    )

    private fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun scanState(wm: WifiManager): WifiScanState = when {
        !hasFineLocation() -> WifiScanState.NO_PERMISSION
        !runCatching { wm.isWifiEnabled }.getOrDefault(false) -> WifiScanState.WIFI_OFF
        app.getSystemService(LocationManager::class.java)?.let { LocationManagerCompat.isLocationEnabled(it) } != true ->
            WifiScanState.LOCATION_OFF
        else -> WifiScanState.READY
    }

    /** 系统的扫描次数限制开着吗；Android 10 问不到，为 null。 */
    private fun throttleEnabled(wm: WifiManager): Boolean? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { wm.isScanThrottleEnabled }.getOrNull() else null

    /** 请求一次扫描；系统拒绝（次数限制、正忙）或没有权限返回 false。 */
    @Suppress("DEPRECATION") // startScan：Android 9 起标为过时，仍是应用请求扫描的唯一办法
    @SuppressLint("MissingPermission")
    private fun requestScan(wm: WifiManager): Boolean {
        val ok = try {
            wm.startScan()
        } catch (e: SecurityException) {
            Log.w(TAG, "startScan 被拒绝", e)
            false
        }
        Log.i(TAG, "startScan accepted=$ok")
        return ok
    }

    @SuppressLint("MissingPermission")
    private fun readResults(wm: WifiManager): List<WifiAccessPoint> = try {
        WifiScanMath.dedupe(wm.scanResults.mapNotNull { it.toAccessPoint() })
    } catch (e: SecurityException) {
        Log.w(TAG, "读扫描结果被拒绝", e)
        emptyList()
    } catch (e: RuntimeException) {
        Log.w(TAG, "读扫描结果失败", e)
        emptyList()
    }

    /** 所有 Wi-Fi 网络（包括没有互联网的），不只是默认网络。 */
    private fun wifiRequest(): NetworkRequest = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()

    /**
     * 读一次。连上的判断取两者之一：网络回调里有 Wi-Fi 网络，或者请求方状态是「已完成」
     * （注册回调后第一次读的时候回调可能还没来）。
     */
    @Suppress("DEPRECATION") // getConnectionInfo：见类说明
    private fun read(wm: WifiManager, hasWifiNetwork: Boolean, width: WidthLookup): WifiReading {
        val now = SystemClock.elapsedRealtimeNanos()
        val enabled = runCatching { wm.isWifiEnabled }.getOrDefault(false)
        val info: WifiInfo? = if (enabled) runCatching { wm.connectionInfo }.getOrNull() else null
        val connected = enabled && (hasWifiNetwork || info?.supplicantState == SupplicantState.COMPLETED)
        if (info == null || !connected) {
            return WifiMath.reading(enabled, false, 0, 0, 0, null, null, null, now)
        }
        return WifiMath.reading(
            enabled = true,
            connected = true,
            rawRssi = info.rssi,
            rawFrequency = info.frequency,
            rawLinkSpeed = info.linkSpeed,
            standard = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) info.wifiStandard else null,
            securityType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) info.currentSecurityType else null,
            width = width[info.bssid],
            timestampNanos = now,
            ssid = WifiMath.ssidOf(info.ssid),
            bssid = info.bssid,
        )
    }

    /**
     * 带宽：按 BSSID 在扫描结果里找，同一个 BSSID 最多每 [WIDTH_REFRESH_MILLIS] 查一次（扫描结果只在系统扫描后才变）。
     * 没有位置权限时系统把 BSSID 换成 02:00:00:00:00:00，直接返回 null，不去读扫描结果。
     * 只在轮询的那一个协程里用。
     */
    private inner class WidthLookup(private val wm: WifiManager) {
        private var bssid: String? = null
        private var checkedAt = 0L
        private var value: WifiChannelWidth? = null

        operator fun get(current: String?): WifiChannelWidth? {
            if (!WifiMath.isRealBssid(current)) {
                bssid = null
                value = null
                return null
            }
            val now = SystemClock.elapsedRealtime()
            if (current != bssid || now - checkedAt >= WIDTH_REFRESH_MILLIS) {
                bssid = current
                checkedAt = now
                value = WifiMath.channelWidthFor(current, scanEntries())
            }
            return value
        }

        private fun scanEntries(): List<ScanEntry> {
            val fine = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            if (!fine) return emptyList()
            return runCatching { wm.scanResults.map { ScanEntry(it.BSSID, it.channelWidth) } }
                .getOrElse {
                    Log.w(TAG, "读扫描结果失败", it)
                    emptyList()
                }
        }
    }

    private companion object {
        const val TAG = "WifiSource"

        /** 轮询间隔：每秒两次。系统自己的 RSSI 更新更慢，再快没有意义。 */
        const val POLL_MILLIS = 500L

        /** 同一个接入点的带宽多久重新查一次扫描结果。 */
        const val WIDTH_REFRESH_MILLIS = 10_000L

        /** 接入点快照每秒一份。 */
        const val SCAN_TICK_MILLIS = 1_000L

        /** 没有广播时也每隔这么久重读一次扫描结果（系统缓存可能被别的扫描更新了）。 */
        const val RESULTS_REFRESH_MILLIS = 5_000L

        /** 请求扫描之后最多等这么久结果广播；扫描一般 2–4 秒完成。 */
        const val PENDING_TIMEOUT_MILLIS = 15_000L
    }
}

/** 扫描结果 → [WifiAccessPoint]。占位 BSSID、无效 RSSI 的去掉。 */
@Suppress("DEPRECATION") // SSID 字段：Android 13 起建议用 getWifiSsid()，字段仍然有效，而且是解码好的文字
private fun ScanResult.toAccessPoint(): WifiAccessPoint? {
    val mac = BSSID?.takeIf(WifiMath::isRealBssid)?.lowercase() ?: return null
    val rssi = WifiMath.rssi(level) ?: return null
    val freq = WifiMath.frequency(frequency) ?: return null
    val width = WifiMath.channelWidthOf(channelWidth)
    return WifiAccessPoint(
        bssid = mac,
        ssid = WifiScanMath.ssidOf(SSID),
        rssiDbm = rssi,
        frequencyMhz = freq,
        centerMhz = WifiScanMath.centerOf(freq, centerFreq0, width),
        centerMhz2 = WifiScanMath.secondCenterOf(centerFreq1, width),
        width = width,
        generation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) WifiMath.generationOf(wifiStandard, freq) else null,
        security = WifiScanMath.securityOf(capabilities),
        rtt = is80211mcResponder,
        // timestamp 是开机以来的微秒数
        lastSeenNanos = timestamp * 1_000L,
        rtt80211az = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && is80211azNtbResponder,
        beacon = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) beaconOf(this) else null,
        mldAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { apMldMacAddress?.toString()?.lowercase() }.getOrNull()
        } else {
            null
        },
    )
}

/**
 * 信息元素 → [WifiBeacon]。读扫描结果时做一次（约 5 秒一次或收到广播时），不放到页面状态里每秒重算。
 * `getBytes()` 给的是 ByteBuffer，用副本读，不动系统那份的读写位置。
 */
@RequiresApi(Build.VERSION_CODES.R)
private fun beaconOf(result: ScanResult): WifiBeacon? = runCatching {
    parseBeacon(
        result.informationElements.orEmpty().map { e ->
            val buf = e.bytes.duplicate()
            RawElement(e.id, e.idExt, ByteArray(buf.remaining()).also { buf.get(it) })
        },
    )
}.onFailure { Log.w("WifiSource", "读信息元素失败", it) }.getOrNull()
