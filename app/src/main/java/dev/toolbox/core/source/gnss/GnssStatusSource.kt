package dev.toolbox.core.source.gnss

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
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
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow

/** 星座。天空图的形状按它画；QZSS、NavIC、SBAS 等归为 [OTHER]。 */
enum class Constellation { GPS, BEIDOU, GALILEO, GLONASS, OTHER }

/** 一颗卫星在某一时刻的状态（来自 `GnssStatus`）。 */
data class Satellite(
    val constellation: Constellation,
    val svid: Int,
    /** 载噪比 C/N0，dB-Hz。 */
    val cn0DbHz: Float,
    val elevationDegrees: Float,
    val azimuthDegrees: Float,
    val usedInFix: Boolean,
    /** 载波频率（Hz），用来区分 L1 / L5；系统不报告时为 null。 */
    val carrierFrequencyHz: Float?,
    /** 系统的星座编号（`GnssStatus.CONSTELLATION_*`），[OTHER] 里区分 QZSS / NavIC / SBAS 用。 */
    val constellationType: Int = GnssStatus.CONSTELLATION_UNKNOWN,
    /** 系统是否有这颗星的星历 / 历书（没有时方位角和仰角不可信）。 */
    val hasPosition: Boolean = true,
)

/** 一次 `GnssStatus` 回调：当前可见的全部卫星。 */
data class GnssSnapshot(
    val satellites: List<Satellite>,
    override val timestampNanos: Long,
) : Reading

data class GnssInfo(
    override val name: String,
    override val vendor: String,
    /** `LocationManager.gnssYearOfHardware`；不报告为 null。 */
    val yearOfHardware: Int?,
) : SourceInfo

/**
 * GNSS 状态数据源（卫星列表），每秒约一次。
 *
 * - 订阅时注册 `GnssStatus.Callback`，同时向 GPS 提供者请求每秒一次的定位：很多机型只有在有人要定位时
 *   才开 GNSS 引擎，否则收不到卫星。这个请求只用来让接收机保持工作，定位结果在这里直接丢掉；
 *   需要定位结果（水平精度）的页面另外订阅 [dev.toolbox.core.source.location.LocationSource.gnssFixes]，
 *   系统会把两个请求合并成一次。
 * - 没有订阅者或 app 不在前台时立即注销两者（[shareWhileForeground]）。
 * - 需要精确位置权限；没有权限、没有 GPS 提供者时流直接结束，不抛异常。系统定位开关关着时注册成功但
 *   收不到回调，页面用权限闸门的 locationEnabled 提示用户。
 *
 * 日志标签 `GnssStatusSource` 打印每次注册和注销。
 */
class GnssStatusSource(
    private val context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) : DataSource<GnssSnapshot> {
    override val key: SourceKey = DataSourceId.GNSS.key
    override val id = DataSourceId.GNSS

    private val manager: LocationManager? = context.getSystemService(LocationManager::class.java)

    // 要问系统服务，用到才问：数据源在应用启动时就建好了，那时主线程正忙着画第一帧
    override val info: GnssInfo by lazy {
        GnssInfo(
            name = runCatching { manager?.gnssHardwareModelName }.getOrNull().orEmpty(),
            vendor = "",
            yearOfHardware = runCatching { manager?.gnssYearOfHardware }.getOrNull()?.takeIf { it > 0 },
        )
    }

    // 卫星回调在这条线程上转换，不占主线程
    private val handler: Handler by lazy { Handler(HandlerThread("gnss-status").apply { start() }.looper) }

    @SuppressLint("MissingPermission")
    override val readings: SharedFlow<GnssSnapshot> = callbackFlow {
        val lm = manager
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (lm == null || !fine || !lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            Log.i(TAG, "无精确位置权限或无 GPS，不注册")
            close()
            return@callbackFlow
        }
        val callback = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                trySend(GnssSnapshot(status.toSatellites(), SystemClock.elapsedRealtimeNanos()))
            }

            override fun onStopped() {
                // 引擎停了（例如定位开关被关掉）：发一个空列表，页面不要继续显示旧卫星
                trySend(GnssSnapshot(emptyList(), SystemClock.elapsedRealtimeNanos()))
            }
        }
        // 只为让接收机保持工作，结果不用
        val keepAlive = LocationListener { }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                lm.registerGnssStatusCallback({ handler.post(it) }, callback)
            } else {
                lm.registerGnssStatusCallback(callback, handler)
            }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, keepAlive, handler.looper)
        } catch (e: SecurityException) {
            Log.w(TAG, "注册被拒绝", e)
            lm.unregisterGnssStatusCallback(callback)
            lm.removeUpdates(keepAlive)
            close()
            return@callbackFlow
        }
        Log.i(TAG, "register")
        awaitClose {
            lm.unregisterGnssStatusCallback(callback)
            lm.removeUpdates(keepAlive)
            Log.i(TAG, "unregister")
        }
    }.shareWhileForeground(foreground, scope)

    private companion object {
        const val TAG = "GnssStatusSource"
    }
}

internal fun GnssStatus.toSatellites(): List<Satellite> = List(satelliteCount) { i ->
    val type = getConstellationType(i)
    Satellite(
        constellation = constellationOf(type),
        svid = getSvid(i),
        cn0DbHz = getCn0DbHz(i),
        elevationDegrees = getElevationDegrees(i),
        azimuthDegrees = getAzimuthDegrees(i),
        usedInFix = usedInFix(i),
        carrierFrequencyHz = if (hasCarrierFrequencyHz(i)) getCarrierFrequencyHz(i) else null,
        constellationType = type,
        // 没有星历时系统把方位角和仰角都报成 0
        hasPosition = getElevationDegrees(i) != 0f || getAzimuthDegrees(i) != 0f,
    )
}

/** 系统星座编号 → 天空图的五类。 */
fun constellationOf(type: Int): Constellation = when (type) {
    GnssStatus.CONSTELLATION_GPS -> Constellation.GPS
    GnssStatus.CONSTELLATION_BEIDOU -> Constellation.BEIDOU
    GnssStatus.CONSTELLATION_GALILEO -> Constellation.GALILEO
    GnssStatus.CONSTELLATION_GLONASS -> Constellation.GLONASS
    else -> Constellation.OTHER
}
