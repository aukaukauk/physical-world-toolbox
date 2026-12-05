package dev.toolbox.core.source.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.altitude.AltitudeConverter
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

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
 * 一次卫星定位的完整结果（[LocationSource.gnssLocations]）。系统没给的项都是 null，不补 0。
 *
 * 精度都是系统给的估计（68% 置信），不是实测误差。
 */
data class GnssLocation(
    val latitude: Double,
    val longitude: Double,
    /** 水平精度（68% 置信半径，米）。 */
    val accuracyMeters: Float?,
    /** WGS84 椭球高（米），GNSS 直接给的就是它；没有（2D 定位）为 null。 */
    val altitudeMeters: Double?,
    /** 椭球高的垂直精度（68%，米）。 */
    val verticalAccuracyMeters: Float?,
    /**
     * 海平面高（大地水准面以上，米）。系统直接给出的，或 Android 14 起用系统的 `AltitudeConverter`
     * 由椭球高换算的；更早的系统、换算失败或没有椭球高时为 null。
     */
    val mslAltitudeMeters: Double?,
    /** 海平面高的精度（68%，米），含大地水准面模型的误差。 */
    val mslAltitudeAccuracyMeters: Float?,
    /** 水平速度（米 / 秒）。 */
    val speedMetersPerSecond: Float?,
    /** 速度精度（68%，米 / 秒）。 */
    val speedAccuracyMetersPerSecond: Float?,
    /** 运动方向（真北起顺时针，0–360°）。静止时系统通常不给。 */
    val bearingDegrees: Float?,
    /** 方向精度（68%，度）。 */
    val bearingAccuracyDegrees: Float?,
    val provider: String,
    /** 定位时刻的 UTC 时间（毫秒，GNSS 时间换算来的）。 */
    val timeMillis: Long,
    /** 定位时刻（`elapsedRealtimeNanos` 基准，开机以来，单调）。 */
    override val timestampNanos: Long,
    /** 这次结果来自模拟位置应用（开发者选项里的「模拟位置信息应用」），不是卫星算出来的。 */
    val isMock: Boolean = false,
) : Reading {
    companion object {
        /** [location] 里有什么取什么（海平面高要么系统直接给，要么已由 `AltitudeConverter` 写进 [location]）。 */
        fun from(location: Location): GnssLocation {
            val msl = mslOf(location)
            return GnssLocation(
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
                altitudeMeters = if (location.hasAltitude()) location.altitude else null,
                verticalAccuracyMeters = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters else null,
                mslAltitudeMeters = msl?.first,
                mslAltitudeAccuracyMeters = msl?.second,
                speedMetersPerSecond = if (location.hasSpeed()) location.speed else null,
                speedAccuracyMetersPerSecond =
                    if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond else null,
                bearingDegrees = if (location.hasBearing()) location.bearing else null,
                bearingAccuracyDegrees = if (location.hasBearingAccuracy()) location.bearingAccuracyDegrees else null,
                provider = location.provider.orEmpty(),
                timeMillis = location.time,
                timestampNanos = location.elapsedRealtimeNanos,
                isMock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    location.isMock
                } else {
                    @Suppress("DEPRECATION")
                    location.isFromMockProvider
                },
            )
        }

        /** 系统直接给的海平面高和精度（Android 14 起才有这两个字段）。 */
        private fun mslOf(location: Location): Pair<Double, Float?>? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && location.hasMslAltitude()) {
                val accuracy = if (location.hasMslAltitudeAccuracy()) location.mslAltitudeAccuracyMeters else null
                return location.mslAltitudeMeters to accuracy
            }
            return null
        }
    }
}

/**
 * 位置。三种用法：
 * - [currentApproximate]：一次性拿一个大致位置（指南针算磁偏角用），只需要大致位置权限。
 * - [gnssFixes]：持续的卫星定位结果，需要精确位置权限，遵守 [dev.toolbox.core.source.DataSource] 的共享和前台约定。
 * - [gnssLocations]：和 [gnssFixes] 同一个提供者、同样的约定，带上精度、海拔（椭球高和海平面高）、速度、方向的完整结果。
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
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper())
        } catch (e: SecurityException) {
            Log.w(TAG, "gnssFixes: 注册被拒绝", e)
            close()
            return@callbackFlow
        }
        Log.i(TAG, "register gnssFixes")
        awaitClose {
            lm.removeUpdates(listener)
            Log.i(TAG, "unregister gnssFixes")
        }
    }.shareWhileForeground(foreground, scope)

    /**
     * 卫星定位的完整结果（[GnssLocation]），每秒一次。需要精确位置权限；没有权限、没有 GPS 提供者时流直接结束，不抛异常。
     * 和 [gnssFixes] 一样共享注册、没人订阅立即注销、退到后台注销（两者各自向 GPS 提供者请求，系统会合并成一次）。
     *
     * 海平面高：系统直接给了就用；没给而系统是 Android 14 及以上时，在 IO 线程上用 `AltitudeConverter` 由椭球高换算
     * （第一次要加载大地水准面模型，之后很快）；更早的系统为 null，页面写明显示的是椭球高。
     *
     * 日志标签 `LocationSource` 打印每次注册和注销。
     */
    @SuppressLint("MissingPermission")
    val gnssLocations: SharedFlow<GnssLocation> = callbackFlow {
        val lm = manager
        if (lm == null || !hasFine || !lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            Log.i(TAG, "gnssLocations: 无权限或无 GPS，不注册")
            close()
            return@callbackFlow
        }
        // 系统回调给的对象之后可能被改写，复制一份再交给下游
        val listener = LocationListener { trySend(Location(it)) }
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper())
        } catch (e: SecurityException) {
            Log.w(TAG, "gnssLocations: 注册被拒绝", e)
            close()
            return@callbackFlow
        }
        Log.i(TAG, "register gnssLocations")
        awaitClose {
            lm.removeUpdates(listener)
            Log.i(TAG, "unregister gnssLocations")
        }
    }.map(::toGnssLocation)
        .flowOn(Dispatchers.IO)
        .shareWhileForeground(foreground, scope)

    // 换算器自己缓存大地水准面模型，整个 app 用一个；只在 IO 线程上用
    private val mslConverter: MslConverter? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) MslConverter(context.applicationContext) else null
    }

    /** 补上海平面高（系统没直接给、且能换算时）。换算失败照样发出，海平面高为 null。 */
    private fun toGnssLocation(location: Location): GnssLocation {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val converted = mslConverter?.withMsl(location)
            if (converted != null) return GnssLocation.from(converted)
        }
        return GnssLocation.from(location)
    }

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

/**
 * 椭球高 → 海平面高（Android 14 起的系统 `AltitudeConverter`）。会阻塞（第一次加载大地水准面模型），只在后台线程上调用。
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private class MslConverter(private val context: Context) {
    private val converter = AltitudeConverter()

    /** 系统已经给了海平面高、或者没有椭球高时返回 null（不用换算 / 没法换算）；换算失败也返回 null。 */
    fun withMsl(location: Location): Location? {
        if (location.hasMslAltitude() || !location.hasAltitude()) return null
        return try {
            Location(location).also { converter.addMslAltitudeToLocation(context, it) }
        } catch (e: IOException) {
            Log.w(TAG, "海平面高换算失败", e)
            null
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "海平面高换算失败", e)
            null
        }
    }

    private companion object {
        const val TAG = "LocationSource"
    }
}
