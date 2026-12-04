package dev.toolbox.core.source.wifi

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.DataSource
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SourceInfo
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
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
    private val wifi: WifiManager? = app.getSystemService(WifiManager::class.java)
    private val connectivity: ConnectivityManager? = app.getSystemService(ConnectivityManager::class.java)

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
    }
}
