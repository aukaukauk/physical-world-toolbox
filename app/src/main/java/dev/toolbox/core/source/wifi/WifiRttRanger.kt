package dev.toolbox.core.source.wifi

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Wi-Fi RTT 测距（`WifiRttManager`）的一层薄封装。交给界面的数据（[RttRound]、[RttResult]）不带 Android 类。
 *
 * - 发请求要系统的 `ScanResult`（`RangingRequest.Builder.addAccessPoint`，Android 10 起都可用；
 *   Android 13 起的 `ResponderConfig.Builder` 在 10–12 上没有），扫描模型里不保留它，所以这里按 BSSID
 *   在系统缓存的扫描结果（`getScanResults`，不触发扫描）里找，最多每 [SCAN_CACHE_MILLIS] 重读一次。
 * - 权限：`startRanging` 要精确位置、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_STATE`，Android 13 起再加 `NEARBY_WIFI_DEVICES`
 *   （SDK 的 `@RequiresPermission`）。没有时整轮记为 [RttFailure.NO_PERMISSION]，不抛异常。这里从不申请权限。
 * - [rounds] 和 [availability] 都只在 app 前台、有人收集时工作；退到后台立即停。
 *
 * 日志标签 `WifiRtt` 打印开始、停止和整轮失败。
 */
class WifiRttRanger(context: Context, private val foreground: StateFlow<Boolean>) {
    private val app = context.applicationContext
    private val rtt: WifiRttManager? = app.getSystemService(WifiRttManager::class.java)
    private val wifi: WifiManager? = app.getSystemService(WifiManager::class.java)

    /** 本机声明支持 Wi-Fi RTT（`FEATURE_WIFI_RTT`）并且拿得到 `WifiRttManager`。 */
    val supported: Boolean = rtt != null && app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT)

    /** 一次请求最多几个接入点（系统常量，目前是 10）。 */
    val maxPeers: Int = RangingRequest.getMaxPeers()

    /**
     * 测距现在能不能用（`isAvailable`）。先注册 `ACTION_WIFI_RTT_STATE_CHANGED` 再读一次（官方文档要求的顺序，
     * 不会漏掉中间的变化），之后每次广播重读。Wi-Fi 关着、开着热点或网络共享（看芯片）、定位关着时为 false。
     * 本机不支持时只发一个 false。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun availability(): Flow<Boolean> = foreground.flatMapLatest { inForeground ->
        if (inForeground) availabilitySession() else emptyFlow()
    }.distinctUntilChanged()

    private fun availabilitySession(): Flow<Boolean> = callbackFlow {
        val manager = rtt
        if (manager == null || !supported) {
            trySend(false)
            close()
            return@callbackFlow
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(runCatching { manager.isAvailable }.getOrDefault(false))
            }
        }
        // 系统广播：不导出的接收器照样收得到系统发的广播
        ContextCompat.registerReceiver(
            app,
            receiver,
            IntentFilter(WifiRttManager.ACTION_WIFI_RTT_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        trySend(runCatching { manager.isAvailable }.getOrDefault(false))
        awaitClose { runCatching { app.unregisterReceiver(receiver) } }
    }.flowOn(Dispatchers.IO)

    /**
     * 周期性测距：每轮发给 [targets] 最新的那份接入点（BSSID，小写），回来一轮发一份 [RttRound]。
     * 前一轮没回来不发下一轮；两轮的开始大约相隔 [WifiRttMath.PERIOD_MILLIS]（[WifiRttMath.delayBeforeNext]）。
     * [targets] 变了不打断正在进行的一轮，下一轮再用新的。[targets] 为空时等着，不发请求。
     * app 退到后台时停（正在进行的一轮的结果丢掉），回到前台接着测。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun rounds(targets: Flow<List<String>>): Flow<RttRound> = foreground.flatMapLatest { inForeground ->
        if (inForeground && supported) roundLoop(targets) else emptyFlow()
    }

    private fun roundLoop(targets: Flow<List<String>>): Flow<RttRound> = channelFlow {
        val latest = MutableStateFlow<List<String>>(emptyList())
        launch { targets.collect { latest.value = it } }
        val cache = ScanCache()
        Log.i(TAG, "ranging start")
        try {
            while (isActive) {
                val list = latest.first { it.isNotEmpty() }
                val started = SystemClock.elapsedRealtime()
                val round = rangeOnce(list, cache, started)
                send(round)
                if (round.failure != null) Log.w(TAG, "round failed: ${round.failure}")
                delay(WifiRttMath.delayBeforeNext(SystemClock.elapsedRealtime() - started))
            }
        } finally {
            Log.i(TAG, "ranging stop")
        }
    }.flowOn(Dispatchers.IO)

    private fun hasPermissions(): Boolean {
        val needed = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_WIFI_STATE)
            add(Manifest.permission.CHANGE_WIFI_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        return needed.all { ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED }
    }

    @SuppressLint("MissingPermission") // 先查过 hasPermissions；SecurityException 另外接住
    private suspend fun rangeOnce(bssids: List<String>, cache: ScanCache, started: Long): RttRound {
        fun failed(f: RttFailure) = RttRound(SystemClock.elapsedRealtime(), SystemClock.elapsedRealtime() - started, emptyList(), f)
        val manager = rtt ?: return failed(RttFailure.NOT_AVAILABLE)
        if (!hasPermissions()) return failed(RttFailure.NO_PERMISSION)
        val found = cache.lookup(bssids)
        val missing = bssids.filter { it !in found }
        if (found.isEmpty()) {
            return RttRound(
                SystemClock.elapsedRealtime(),
                SystemClock.elapsedRealtime() - started,
                missing.map { RttResult(it, RttResultStatus.NOT_IN_SCAN) },
                RttFailure.NO_TARGETS,
            )
        }
        val request = try {
            RangingRequest.Builder().apply { found.values.take(maxPeers).forEach { addAccessPoint(it) } }.build()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "build request", e)
            return failed(RttFailure.REJECTED)
        }
        val outcome: Outcome = withTimeoutOrNull(WifiRttMath.ROUND_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine<Outcome> { cont -> start(manager, request, cont) }
        } ?: Outcome.Failed(RttFailure.TIMEOUT)
        val finished = SystemClock.elapsedRealtime()
        return when (outcome) {
            is Outcome.Failed -> RttRound(finished, finished - started, emptyList(), outcome.failure)
            is Outcome.Results -> RttRound(
                finished,
                finished - started,
                outcome.results + missing.map { RttResult(it, RttResultStatus.NOT_IN_SCAN) },
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun start(manager: WifiRttManager, request: RangingRequest, cont: CancellableContinuation<Outcome>) {
        // 回调只认第一次；超时或页面离开后再来的回调丢掉（系统没有给应用取消测距的接口）
        val done = AtomicBoolean(false)
        fun finish(o: Outcome) {
            if (done.compareAndSet(false, true) && cont.isActive) cont.resume(o)
        }
        val callback = object : RangingResultCallback() {
            override fun onRangingResults(results: List<RangingResult>) = finish(Outcome.Results(results.mapNotNull { it.toResult() }))
            override fun onRangingFailure(code: Int) = finish(Outcome.Failed(WifiRttMath.failureOf(code)))
        }
        try {
            manager.startRanging(request, DirectExecutor, callback)
        } catch (e: SecurityException) {
            Log.w(TAG, "startRanging denied", e)
            finish(Outcome.Failed(RttFailure.NO_PERMISSION))
        } catch (e: RuntimeException) {
            Log.w(TAG, "startRanging failed", e)
            finish(Outcome.Failed(RttFailure.REJECTED))
        }
    }

    private sealed interface Outcome {
        data class Results(val results: List<RttResult>) : Outcome
        data class Failed(val failure: RttFailure) : Outcome
    }

    /** 系统缓存的扫描结果按 BSSID 存一份；要找的不在里面或者存得太久时重读。只在测距的那个协程里用。 */
    private inner class ScanCache {
        private var byBssid: Map<String, ScanResult> = emptyMap()
        private var readAt = Long.MIN_VALUE / 2

        @SuppressLint("MissingPermission") // 调用前查过精确位置权限
        fun lookup(bssids: List<String>): Map<String, ScanResult> {
            val now = SystemClock.elapsedRealtime()
            val stale = now - readAt >= SCAN_CACHE_MILLIS
            val incomplete = bssids.any { it !in byBssid } && now - readAt >= MISSING_RETRY_MILLIS
            if (stale || incomplete) {
                byBssid = runCatching { wifi?.scanResults.orEmpty() }
                    .onFailure { Log.w(TAG, "read scan results", it) }
                    .getOrDefault(emptyList())
                    .filter { it.BSSID != null }
                    .groupBy { it.BSSID.lowercase() }
                    .mapValues { (_, same) -> same.maxBy { it.timestamp } }
                readAt = now
            }
            return bssids.mapNotNull { b -> byBssid[b]?.let { b to it } }.toMap()
        }
    }

    private companion object {
        const val TAG = "WifiRtt"

        /** 扫描结果最多用多久就重读（系统缓存只在扫描后才变，这里不用读得太勤）。 */
        const val SCAN_CACHE_MILLIS = 5_000L

        /** 要找的接入点不在缓存里时，最快多久重读一次。 */
        const val MISSING_RETRY_MILLIS = 1_000L
    }
}

/** 回调直接在系统的 Binder 线程上跑：里面只是恢复协程。 */
private object DirectExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

/** 系统结果 → [RttResult]。没有 MAC 地址的（Wi-Fi Aware 对端）不要；失败的结果只留状态（其余字段读了会抛异常）。 */
private fun RangingResult.toResult(): RttResult? {
    val mac = macAddress?.toString()?.lowercase() ?: return null
    val status = WifiRttMath.resultStatusOf(this.status)
    if (status != RttResultStatus.SUCCESS) return RttResult(mac, status)
    return runCatching {
        RttResult(
            bssid = mac,
            status = status,
            distanceMm = distanceMm,
            stdDevMm = distanceStdDevMm,
            rssiDbm = rssi,
            attempted = numAttemptedMeasurements,
            successful = numSuccessfulMeasurements,
        )
    }.getOrElse { RttResult(mac, RttResultStatus.FAIL) }
}
