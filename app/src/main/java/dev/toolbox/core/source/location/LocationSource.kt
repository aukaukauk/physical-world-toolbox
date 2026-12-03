package dev.toolbox.core.source.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull

/** 一次定位结果。 */
data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    /** 海拔（WGS84 椭球高，米）；没有为 null。 */
    val altitudeMeters: Double?,
    /** 水平精度（68% 置信半径，米）；没有为 null。 */
    val accuracyMeters: Float?,
    val provider: String,
    /** 定位时刻的墙上时间（毫秒），`GeomagneticField` 需要它。 */
    val timeMillis: Long,
    override val timestampNanos: Long,
) : Reading {
    companion object {
        fun from(location: Location) = LocationFix(
            latitude = location.latitude,
            longitude = location.longitude,
            altitudeMeters = if (location.hasAltitude()) location.altitude else null,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
            provider = location.provider.orEmpty(),
            timeMillis = location.time,
            timestampNanos = location.elapsedRealtimeNanos,
        )
    }
}

/**
 * 位置。两种用法：
 * - [currentApproximate]：一次性拿一个大致位置（指南针算磁偏角用），只需要大致位置权限。
 * - [gnssFixes]：持续的卫星定位结果，需要精确位置权限，遵守 [dev.toolbox.core.source.DataSource] 的共享和前台约定。
 *
 * 以后的 GNSS 状态（卫星列表）是 [dev.toolbox.core.source.gnss.GnssStatusSource]，和它并列，不放在这里。
 *
 * 没有权限时：[currentApproximate] 返回 null；[gnssFixes] 不发出读数。订阅前先过权限闸门。
 * 系统定位开关关着时同理，页面用 [isLocationEnabled] 或权限闸门里的状态提示用户。
 */
class LocationSource(
    private val context: Context,
    private val foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) {
    private val manager: LocationManager? = context.getSystemService(LocationManager::class.java)

    fun isLocationEnabled(): Boolean = manager?.let { LocationManagerCompat.isLocationEnabled(it) } == true

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private val hasFine get() = granted(Manifest.permission.ACCESS_FINE_LOCATION)
    private val hasAny get() = hasFine || granted(Manifest.permission.ACCESS_COARSE_LOCATION)

    /**
     * 一次性拿一个大致位置：先用几分钟内的缓存，没有就等一次新定位，超时后退回到任意旧缓存。
     * 拿不到返回 null。
     *
     * 遵守前台约定：app 退到后台时立即取消正在进行的请求、注销系统侧的监听；回到前台后重新开始
     * （超时也重新计）。在后台调用时挂起到回到前台为止。调用方取消协程同样会注销监听。
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun currentApproximate(timeoutMillis: Long = 15_000, maxAgeMillis: Long = 10 * 60_000): LocationFix? =
        foreground
            .transformLatest { inForeground ->
                if (inForeground) {
                    emit(currentApproximateNow(timeoutMillis, maxAgeMillis))
                } else {
                    Log.i(TAG, "currentApproximate: 退到后台，等回到前台再定位")
                }
            }
            .first()

    @SuppressLint("MissingPermission")
    private suspend fun currentApproximateNow(timeoutMillis: Long, maxAgeMillis: Long): LocationFix? {
        val lm = manager ?: return null
        if (!hasAny) return null
        val providers = approximateProviders(lm)

        val cached = providers.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.elapsedRealtimeNanos }
        val ageMillis = cached?.let { (android.os.SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 1_000_000 }
        if (cached != null && ageMillis != null && ageMillis <= maxAgeMillis) return LocationFix.from(cached)

        if (providers.isEmpty()) return cached?.let(LocationFix::from)
        // 各提供者同时请求，谁先给结果用谁：有的机型网络定位不可用，有的室内卫星定位很慢
        val fresh = withTimeoutOrNull(timeoutMillis) {
            providers.map { singleUpdates(lm, it) }.merge().firstOrNull()
        }
        return fresh?.let(LocationFix::from) ?: cached?.let(LocationFix::from)
    }

    /** 卫星定位结果，每秒一次。需要精确位置权限。 */
    @SuppressLint("MissingPermission")
    val gnssFixes: SharedFlow<LocationFix> = callbackFlow {
        val lm = manager
        if (lm == null || !hasFine || !lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            Log.i(TAG, "gnssFixes: 无权限或无 GPS，不注册")
            close()
            return@callbackFlow
        }
        val listener = LocationListener { trySend(LocationFix.from(it)) }
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper())
        Log.i(TAG, "register gnssFixes")
        awaitClose {
            lm.removeUpdates(listener)
            Log.i(TAG, "unregister gnssFixes")
        }
    }.shareWhileForeground(foreground, scope)

    /** 大致位置可用的提供者，按优先级排列。只有大致位置权限时，Android 12 以下不能用 GPS。 */
    private fun approximateProviders(lm: LocationManager): List<String> {
        val enabled = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        val order = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (hasFine || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.GPS_PROVIDER)
        }
        return order.filter { it in enabled }
    }

    @SuppressLint("MissingPermission")
    private fun singleUpdates(lm: LocationManager, provider: String) = callbackFlow {
        val listener = LocationListener { trySend(it) }
        try {
            lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
        } catch (e: SecurityException) {
            Log.w(TAG, "requestLocationUpdates($provider) 被拒绝", e)
            close()
            return@callbackFlow
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "没有提供者 $provider", e)
            close()
            return@callbackFlow
        }
        Log.i(TAG, "register single $provider")
        awaitClose {
            lm.removeUpdates(listener)
            Log.i(TAG, "unregister single $provider")
        }
    }

    private companion object {
        const val TAG = "LocationSource"
    }
}
