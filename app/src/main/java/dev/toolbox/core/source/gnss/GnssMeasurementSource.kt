package dev.toolbox.core.source.gnss

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssMeasurementRequest
import android.location.GnssMeasurementsEvent
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.DataSource
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.Executor

/** 原始观测量现在处在什么状态。 */
enum class GnssRawStatus {
    /** 已注册，还没收到第一个历元。 */
    STARTING,

    /** 正在收到观测量。 */
    RUNNING,

    /** 本机的 GNSS 芯片或驱动不提供原始观测量（`STATUS_NOT_SUPPORTED`，或 Android 12 起的 `GnssCapabilities`）。 */
    NOT_SUPPORTED,

    /** 系统定位开关关着（`STATUS_LOCATION_DISABLED`）。 */
    LOCATION_DISABLED,

    /** 没有精确位置权限，或者系统不允许（`STATUS_NOT_ALLOWED`）。 */
    NOT_ALLOWED,
}

/**
 * 一个历元（约每秒一次）的原始观测量。状态不是 [GnssRawStatus.RUNNING] 时观测量为空。
 *
 * @property agc Android 13 起整个历元一组的 AGC；更早的系统为空，AGC 在各条观测量里。
 * @property clock 这一历元的接收机钟（`GnssClock` 的拷贝）；状态不是 RUNNING 时为 null。
 * @property reference 算伪距用的钟基准：这次订阅里第一次拿到的 `fullBiasNanos + biasNanos`，硬件钟不连续时重取
 *   （见 [ClockReferenceTracker]）。这一历元没有 `fullBiasNanos` 时为 null，这时所有观测量都没有伪距。
 * @property gpsTimeNanos 这一历元的接收时刻，GPS 时（从 1980-01-06 起的纳秒，按 [reference] 换算，含接收机钟差）；
 *   [reference] 为 null 时为 null。
 */
data class GnssMeasurementSnapshot(
    val status: GnssRawStatus,
    val observations: List<GnssObservation>,
    val agc: List<GnssAgc>,
    override val timestampNanos: Long,
    val clock: GnssClockData? = null,
    val reference: ClockReference? = null,
    val gpsTimeNanos: Long? = null,
) : Reading

/**
 * GNSS 原始观测量数据源（`LocationManager.registerGnssMeasurementsCallback`），每个历元发一份 [GnssMeasurementSnapshot]。
 *
 * - 订阅时注册观测量回调，同时向 GPS 提供者请求每秒一次的定位：很多机型只有在有人要定位时才开 GNSS 引擎，
 *   否则收不到观测量。定位结果直接丢掉（和 [GnssStatusSource] 一样，系统会把几个请求合并）。
 * - [readings]（数据源页）在 Android 12 起请求「完整跟踪」（`setFullTracking(true)`）：不让芯片间歇工作，载波相位才连续。
 *   只在页面开着时这样，离开页面、退到后台立即注销（[shareWhileForeground]）。首页列表只要条数，用 [listReadings]，不要求完整跟踪。
 * - Android 12 起系统不再通过 `onStatusChanged` 报告「不支持」，改看 `GnssCapabilities.hasMeasurements()`；
 *   以前的系统照回调的状态走。不支持时照样注册（有的机型能力位报错），收到观测量就改成正在运行。
 * - 没有精确位置权限、没有 GPS 提供者时不注册，发一份 [GnssRawStatus.NOT_ALLOWED] / [GnssRawStatus.NOT_SUPPORTED] 后结束。
 *
 * 日志标签 `GnssMeasurementSource` 打印每次注册和注销。
 */
class GnssMeasurementSource(
    private val context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) : DataSource<GnssMeasurementSnapshot> {
    override val key: SourceKey = DataSourceId.GNSS_MEASUREMENTS.key
    override val id = DataSourceId.GNSS_MEASUREMENTS

    private val manager: LocationManager? = context.getSystemService(LocationManager::class.java)

    // 要问系统服务，用到才问：数据源在应用启动时就建好了，那时主线程正忙着画第一帧
    override val info: GnssInfo by lazy {
        GnssInfo(
            name = runCatching { manager?.gnssHardwareModelName }.getOrNull().orEmpty(),
            vendor = "",
            yearOfHardware = runCatching { manager?.gnssYearOfHardware }.getOrNull()?.takeIf { it > 0 },
        )
    }

    // 回调在这条线程上转换，不占主线程
    private val handler: Handler by lazy { Handler(HandlerThread("gnss-measurements").apply { start() }.looper) }

    /** 数据源页用：Android 12 起请求完整跟踪，载波相位连续。 */
    override val readings: SharedFlow<GnssMeasurementSnapshot> = measurements(fullTracking = true)
        .shareWhileForeground(foreground, scope)

    /**
     * 首页列表用（只显示每历元的条数）：不请求完整跟踪，芯片照常省电。
     * 两个流同时有人订阅时各注册一次，系统按要求高的那个合并。
     */
    val listReadings: SharedFlow<GnssMeasurementSnapshot> = measurements(fullTracking = false)
        .shareWhileForeground(foreground, scope)

    @SuppressLint("MissingPermission")
    private fun measurements(fullTracking: Boolean): Flow<GnssMeasurementSnapshot> = callbackFlow {
        val lm = manager
        fun snapshot(status: GnssRawStatus) =
            GnssMeasurementSnapshot(status, emptyList(), emptyList(), SystemClock.elapsedRealtimeNanos())

        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (lm == null || !lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            Log.i(TAG, "没有 GPS，不注册")
            trySend(snapshot(GnssRawStatus.NOT_SUPPORTED))
            close()
            return@callbackFlow
        }
        if (!fine) {
            Log.i(TAG, "没有精确位置权限，不注册")
            trySend(snapshot(GnssRawStatus.NOT_ALLOWED))
            close()
            return@callbackFlow
        }

        // Android 12 起能力位说不支持时先显示「不支持」，真的收到观测量再改
        val capable = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hasMeasurements(lm)
        var status = if (capable) GnssRawStatus.STARTING else GnssRawStatus.NOT_SUPPORTED
        trySend(snapshot(status))

        // 这次注册的钟基准：伪距和载波相位在整段订阅里对着同一个钟（见 GnssRanging.kt）
        val clockReference = ClockReferenceTracker()
        val callback = object : GnssMeasurementsEvent.Callback() {
            override fun onGnssMeasurementsReceived(event: GnssMeasurementsEvent) {
                status = GnssRawStatus.RUNNING
                trySend(event.toSnapshot(clockReference))
            }

            // Android 12 起这个回调只会报 READY，不能靠它判断「不支持」；以前的系统照它走
            @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
            override fun onStatusChanged(code: Int) {
                val next = when (code) {
                    GnssMeasurementsEvent.Callback.STATUS_NOT_SUPPORTED -> GnssRawStatus.NOT_SUPPORTED
                    GnssMeasurementsEvent.Callback.STATUS_LOCATION_DISABLED -> GnssRawStatus.LOCATION_DISABLED
                    GnssMeasurementsEvent.Callback.STATUS_NOT_ALLOWED -> GnssRawStatus.NOT_ALLOWED
                    else -> return
                }
                Log.i(TAG, "onStatusChanged $code")
                status = next
                trySend(snapshot(next))
            }
        }
        // 只为让接收机保持工作，结果不用
        val keepAlive = LocationListener { }
        val registered = try {
            val ok = register(lm, callback, fullTracking)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, keepAlive, handler.looper)
            ok
        } catch (e: SecurityException) {
            Log.w(TAG, "注册被拒绝", e)
            lm.unregisterGnssMeasurementsCallback(callback)
            lm.removeUpdates(keepAlive)
            trySend(snapshot(GnssRawStatus.NOT_ALLOWED))
            close()
            return@callbackFlow
        }
        if (!registered && status == GnssRawStatus.STARTING) {
            Log.i(TAG, "registerGnssMeasurementsCallback 返回 false")
            trySend(snapshot(GnssRawStatus.NOT_SUPPORTED))
        }
        Log.i(TAG, "register sdk=${Build.VERSION.SDK_INT} full=$fullTracking capable=$capable registered=$registered")
        awaitClose {
            lm.unregisterGnssMeasurementsCallback(callback)
            lm.removeUpdates(keepAlive)
            Log.i(TAG, "unregister full=$fullTracking")
        }
    }

    private val executor = Executor { handler.post(it) }

    @SuppressLint("MissingPermission")
    private fun register(
        lm: LocationManager,
        callback: GnssMeasurementsEvent.Callback,
        fullTracking: Boolean,
    ): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val request = GnssMeasurementRequest.Builder().setFullTracking(fullTracking).build()
            lm.registerGnssMeasurementsCallback(request, executor, callback)
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> lm.registerGnssMeasurementsCallback(executor, callback)
        else -> {
            @Suppress("DEPRECATION")
            lm.registerGnssMeasurementsCallback(callback, handler)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun hasMeasurements(lm: LocationManager): Boolean =
        runCatching { lm.gnssCapabilities.hasMeasurements() }.getOrDefault(true)

    private companion object {
        const val TAG = "GnssMeasurementSource"
    }
}

/** 系统的一个历元 → 快照：拷贝原始量，按 [tracker] 的钟基准算好每条观测量的伪距。在回调线程上调用。 */
private fun GnssMeasurementsEvent.toSnapshot(tracker: ClockReferenceTracker): GnssMeasurementSnapshot {
    val c = clock
    val clockData = GnssClockData(
        timeNanos = c.timeNanos,
        fullBiasNanos = if (c.hasFullBiasNanos()) c.fullBiasNanos else null,
        biasNanos = if (c.hasBiasNanos()) c.biasNanos else null,
        biasUncertaintyNanos = if (c.hasBiasUncertaintyNanos()) c.biasUncertaintyNanos else null,
        driftNanosPerSecond = if (c.hasDriftNanosPerSecond()) c.driftNanosPerSecond else null,
        driftUncertaintyNanosPerSecond = if (c.hasDriftUncertaintyNanosPerSecond()) c.driftUncertaintyNanosPerSecond else null,
        hardwareClockDiscontinuityCount = c.hardwareClockDiscontinuityCount,
        leapSecond = if (c.hasLeapSecond()) c.leapSecond else null,
        elapsedRealtimeNanos = if (c.hasElapsedRealtimeNanos()) c.elapsedRealtimeNanos else null,
        elapsedRealtimeUncertaintyNanos =
            if (c.hasElapsedRealtimeUncertaintyNanos()) c.elapsedRealtimeUncertaintyNanos else null,
    )
    val reference = tracker.update(clockData)
    val observations = measurements.map { m ->
        GnssObservation(
            constellationType = m.constellationType,
            svid = m.svid,
            carrierFrequencyHz = if (m.hasCarrierFrequencyHz()) m.carrierFrequencyHz.toDouble() else null,
            cn0DbHz = m.cn0DbHz,
            pseudorangeRateMps = m.pseudorangeRateMetersPerSecond,
            adrState = m.accumulatedDeltaRangeState,
            agcDb = measurementAgc(m),
            state = m.state,
            receivedSvTimeNanos = m.receivedSvTimeNanos,
            receivedSvTimeUncertaintyNanos = m.receivedSvTimeUncertaintyNanos,
            timeOffsetNanos = m.timeOffsetNanos,
            pseudorangeRateUncertaintyMps = m.pseudorangeRateUncertaintyMetersPerSecond,
            adrMeters = m.accumulatedDeltaRangeMeters,
            adrUncertaintyMeters = m.accumulatedDeltaRangeUncertaintyMeters,
            codeType = if (m.hasCodeType()) m.codeType.takeIf { it != CODE_TYPE_UNKNOWN } else null,
            multipathIndicator = m.multipathIndicator,
        ).withRange(clockData.timeNanos, reference, clockData.leapSecond)
    }
    val agc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) eventAgc(this) else emptyList()
    val time = if (c.hasElapsedRealtimeNanos()) c.elapsedRealtimeNanos else SystemClock.elapsedRealtimeNanos()
    return GnssMeasurementSnapshot(
        status = GnssRawStatus.RUNNING,
        observations = observations,
        agc = agc,
        timestampNanos = time,
        clock = clockData,
        reference = reference,
        gpsTimeNanos = reference?.let { receiverGpsNanos(clockData.timeNanos, it) },
    )
}

/** `GnssMeasurement.CODE_TYPE_UNKNOWN`（API 30 才有这个常量；`getCodeType` 本身 API 29 就有）。 */
private const val CODE_TYPE_UNKNOWN = "UNKNOWN"

/** Android 13 以前每条观测量自己带 AGC（13 起这个字段废弃，改成整个历元一组）。 */
@Suppress("DEPRECATION")
private fun measurementAgc(m: android.location.GnssMeasurement): Double? =
    if (m.hasAutomaticGainControlLevelDb()) m.automaticGainControlLevelDb else null

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun eventAgc(event: GnssMeasurementsEvent): List<GnssAgc> = event.gnssAutomaticGainControls.map {
    GnssAgc(it.constellationType, it.carrierFrequencyHz.toDouble(), it.levelDb)
}
