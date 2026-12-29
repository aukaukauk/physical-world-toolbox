package dev.toolbox.core.source

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorPermission
import dev.toolbox.core.catalog.SensorTypeInfo
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** 系统报告的传感器精度（`SensorManager.SENSOR_STATUS_*`）。指南针的「校准状态」来自这里。 */
enum class SensorAccuracy(@StringRes val label: Int) {
    NO_CONTACT(R.string.accuracy_no_contact),
    UNRELIABLE(R.string.accuracy_unreliable),
    LOW(R.string.accuracy_low),
    MEDIUM(R.string.accuracy_medium),
    HIGH(R.string.accuracy_high),
    ;

    companion object {
        fun fromAndroid(value: Int): SensorAccuracy = when (value) {
            SensorManager.SENSOR_STATUS_NO_CONTACT -> NO_CONTACT
            SensorManager.SENSOR_STATUS_ACCURACY_LOW -> LOW
            SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> MEDIUM
            SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> HIGH
            else -> UNRELIABLE
        }
    }
}

/**
 * 系统怎么上报这个传感器的读数。
 *
 * - [CONTINUOUS]：按采样间隔持续上报。
 * - [ON_CHANGE]：读数变了才报；读数不变时没有新读数，实测采样率为空。
 * - [ONE_SHOT]：触发一次就自动注销（显著运动、手势）。只列出，不持续订阅。
 * - [SPECIAL]：有自己的规则（步伐检测每走一步报一次、倾斜检测等）。照常订阅，读数按事件理解。
 */
enum class ReportingMode(@StringRes val label: Int) {
    CONTINUOUS(R.string.reporting_continuous),
    ON_CHANGE(R.string.reporting_on_change),
    ONE_SHOT(R.string.reporting_one_shot),
    SPECIAL(R.string.reporting_special),
    ;

    companion object {
        fun fromAndroid(mode: Int): ReportingMode = when (mode) {
            Sensor.REPORTING_MODE_CONTINUOUS -> CONTINUOUS
            Sensor.REPORTING_MODE_ON_CHANGE -> ON_CHANGE
            Sensor.REPORTING_MODE_ONE_SHOT -> ONE_SHOT
            else -> SPECIAL
        }
    }
}

/**
 * 一条传感器读数。
 *
 * @property values 系统给的原始数组的拷贝，长度随传感器不同（三轴是 3，旋转向量 4 或 5，光线 / 气压 / 接近是 1，
 *   厂商私有的通常是 16，多出来的位置一般是 0）。
 * @property accuracy 当时的精度；系统单独报告精度变化时，会用上一条数值加新精度再发一条。
 * @property sampleRateHz 最近一秒的实测采样率；不足两条读数时为 null。
 */
class SensorReading(
    val values: FloatArray,
    override val timestampNanos: Long,
    val accuracy: SensorAccuracy,
    val sampleRateHz: Float?,
) : Reading {
    val x: Float get() = values[0]
    val y: Float get() = values.getOrElse(1) { 0f }
    val z: Float get() = values.getOrElse(2) { 0f }

    fun withAccuracy(newAccuracy: SensorAccuracy) =
        SensorReading(values, timestampNanos, newAccuracy, sampleRateHz)

    override fun toString() =
        "SensorReading(${values.joinToString()}, accuracy=$accuracy, rate=$sampleRateHz)"
}

/** 系统报告的传感器硬件信息。 */
data class SensorHardwareInfo(
    override val name: String,
    override val vendor: String,
    val version: Int,
    /** 量程，单位同读数。 */
    val maximumRange: Float,
    /** 分辨率，单位同读数。 */
    val resolution: Float,
    val powerMilliAmps: Float,
    /** 最快采样间隔（微秒）；0 表示「变了才报」。 */
    val minDelayMicros: Int,
    val reportingMode: ReportingMode,
    val isWakeUp: Boolean,
    /**
     * 工具页、数据源详情页向系统请求的采样间隔（微秒）：60 Hz 和 [minDelayMicros] 里较慢的那个。只有列表页在看时
     * 按更慢的间隔注册（见 [SensorSource]），详情页打开时一定是这个。
     * 「变了才报」的传感器只是上限，读数不变就没有新读数。
     */
    val requestedPeriodMicros: Int,
    /** 类型编号（`Sensor.getType()`）；厂商私有的 ≥ 65536。 */
    val type: Int = 0,
    /** 系统给的字符串类型（`Sensor.getStringType()`），如 `android.sensor.accelerometer`、`com.xxx.sensor.yyy`。 */
    val stringType: String = "",
) : SourceInfo {

    /** 系统声明的最快采样率（Hz）：只对「连续」上报且最快间隔有效的传感器有意义，其余为 null。 */
    val nominalRateHz: Float?
        get() = if (reportingMode == ReportingMode.CONTINUOUS && minDelayMicros > 0) 1e6f / minDelayMicros else null

    /** 厂商私有类型。 */
    val isVendorPrivate: Boolean get() = SensorTypes.isVendorType(type)

    companion object {
        /** @param samplingPeriod 传给 `registerListener` 的值：`SENSOR_DELAY_*` 常量或微秒。 */
        fun from(sensor: Sensor, samplingPeriod: Int) = SensorHardwareInfo(
            name = sensor.name.orEmpty(),
            vendor = sensor.vendor.orEmpty(),
            version = sensor.version,
            maximumRange = sensor.maximumRange,
            resolution = sensor.resolution,
            powerMilliAmps = sensor.power,
            minDelayMicros = sensor.minDelay,
            reportingMode = ReportingMode.fromAndroid(sensor.reportingMode),
            isWakeUp = sensor.isWakeUpSensor,
            requestedPeriodMicros = effectivePeriodMicros(samplingPeriod, sensor.minDelay),
            type = sensor.type,
            stringType = sensor.stringType.orEmpty(),
        )
    }
}

/** 一个传感器数据源能不能读到数。界面据此显示「列出但读不到」的原因。 */
sealed interface SensorStatus {
    /** 没有订阅者，或 app 不在前台：没有注册。 */
    data object Idle : SensorStatus

    /** 已注册，正在等读数（「变化时」的传感器读数不变时可能一直没有新读数）。 */
    data object Listening : SensorStatus

    /** 读不到数，不会自己恢复：权限变化后要重新订阅，或者调 [SensorSource.retry]。 */
    data class Unavailable(val reason: SensorUnavailable) : SensorStatus
}

enum class SensorUnavailable(@StringRes val label: Int) {
    /** 一次性触发的传感器，只列出不订阅。 */
    TRIGGER_ONLY(R.string.sensor_unavailable_trigger_only),

    /** 需要本 app 没有的权限（身体活动、身体传感器），见 [SensorTypeInfo.permission]。 */
    NEEDS_PERMISSION(R.string.sensor_unavailable_needs_permission),

    /** 系统拒绝注册：多半是需要系统权限的厂商私有传感器。 */
    REGISTER_FAILED(R.string.sensor_unavailable_register_failed),
}

/**
 * `SensorManager` 里的一个传感器。由 [DataSources] 创建，不要自己 new。
 *
 * 所有订阅者共用一次注册，按订阅者里要得最快的间隔注册（[RateSharedFlow]）：[readings] 按 [samplingPeriodMicros]
 * （默认 [SENSOR_PERIOD_MICROS]，60 Hz）；一屏很多读数的页面用 `readings(LIST_SENSOR_PERIOD_MICROS)`（约 15 Hz）。
 * 只有列表页在看时按 15 Hz 注册，工具页或详情页一打开就换成 60 Hz。传感器最快间隔比请求的慢的按自己的最快间隔。
 * 每条读数都原样发给订阅者；界面不要逐条重算，先用 [perFrame] 合并到每帧一次。
 *
 * 换间隔时读数不断：同一个监听器重复注册同一个传感器会被系统拒绝，不能原地换快慢，所以另用一个监听器按新间隔注册，
 * 收到第一条再注销旧的。光是注册成功还不行，系统要过一会儿才开始把读数发给新的监听器。
 *
 * 读不到数的情况都不抛异常：一次性触发的不注册；需要权限而没有的不注册；系统拒绝注册的停在
 * [SensorStatus.Unavailable]。这些情况下 [readings] 不发出任何读数。
 *
 * @property typeInfo 标准类型和认得的厂商私有类型的说明；其余的为 null。
 * @param registration 注册和注销在哪里执行。[DataSources] 给所有传感器同一个串行的执行器：
 *   `SystemSensorManager` 注册、注销时持有同一把锁，并在锁里等驱动开关传感器；几个传感器同时在
 *   Default 线程上注册、注销会互相等锁（logcat 的 `Long monitor contention`），还占着计算线程。
 *   排成一队后不再争锁。读数回调仍在 [handler] 的线程上。
 */
class SensorSource internal constructor(
    override val key: SourceKey,
    val typeInfo: SensorTypeInfo?,
    private val context: Context,
    private val manager: SensorManager,
    private val sensor: Sensor,
    private val handler: Handler,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
    private val samplingPeriodMicros: Int = SENSOR_PERIOD_MICROS,
    private val registration: CoroutineContext = EmptyCoroutineContext,
) : DataSource<SensorReading> {

    override val info: SensorHardwareInfo = SensorHardwareInfo.from(sensor, samplingPeriodMicros)

    private val label: String = key.builtinId?.name ?: "type=${sensor.type} \"${sensor.name}\""

    private val _status = MutableStateFlow<SensorStatus>(
        if (info.reportingMode == ReportingMode.ONE_SHOT) {
            SensorStatus.Unavailable(SensorUnavailable.TRIGGER_ONLY)
        } else {
            SensorStatus.Idle
        },
    )

    /** 当前能不能读到数。见 [SensorStatus]。 */
    val status: StateFlow<SensorStatus> = _status.asStateFlow()

    private val shared = RateSharedFlow(
        foreground = foreground,
        scope = scope,
        isNewer = { reading, than -> isNewerReading(reading, than, clockMayRestart = info.isVendorPrivate) },
        // 换间隔时不经过这里，状态一直是「已注册」；真正停下来才回到 Idle（读不到数的状态留着）
        onStop = { _status.update { if (it == SensorStatus.Listening) SensorStatus.Idle else it } },
        open = ::register,
    )

    /** 按 [samplingPeriodMicros]（60 Hz）订阅：工具页、数据源详情页用。 */
    override val readings: Flow<SensorReading> = shared.at(samplingPeriodMicros)

    /**
     * 按 [periodMicros] 订阅。一屏显示很多读数的页面传 [LIST_SENSOR_PERIOD_MICROS]（约 15 Hz）：没有别的页面要更快时，
     * 传感器就按这个间隔注册，省电；有的话按快的注册，这里也收到快的读数。
     */
    fun readings(periodMicros: Int): Flow<SensorReading> = shared.at(periodMicros)

    /** 正在收、却没注册上（[SensorStatus.Unavailable]）时再注册一次，不用重新订阅；注册着的时候什么也不做。 */
    fun retry() {
        if (_status.value is SensorStatus.Unavailable) shared.retry()
    }

    /** 按 [periodMicros] 注册的冷流：订阅时注册，取消时注销。每次订阅各用一个监听器，换间隔时新旧两个会同时注册着。 */
    private fun register(periodMicros: Int): Flow<SensorReading> = callbackFlow {
        val unavailable = when {
            info.reportingMode == ReportingMode.ONE_SHOT -> SensorUnavailable.TRIGGER_ONLY
            !hasPermission(typeInfo?.permission) -> SensorUnavailable.NEEDS_PERMISSION
            else -> null
        }
        if (unavailable != null) {
            _status.value = SensorStatus.Unavailable(unavailable)
            Log.i(TAG, "skip $label: $unavailable")
            close()
            awaitClose()
            return@callbackFlow
        }
        val usedAxes = { size: Int -> usedAxisCount(typeInfo, size) }
        val meter = SampleRateMeter()
        var accuracy: SensorAccuracy? = null
        var last: SensorReading? = null
        var dropped = 0
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                // 个别驱动偶尔给出 NaN / 无穷大：整条丢掉，后面的计算和格式化不会碰到
                if (!hasFiniteValues(event.values, usedAxes(event.values.size))) {
                    if (dropped++ == 0) Log.w(TAG, "$label 读数含非有限值，丢弃：${event.values.joinToString()}")
                    return
                }
                val acc = accuracy ?: SensorAccuracy.fromAndroid(event.accuracy)
                val reading = SensorReading(
                    values = event.values.copyOf(),
                    timestampNanos = event.timestamp,
                    accuracy = acc,
                    sampleRateHz = meter.onSample(event.timestamp),
                )
                last = reading
                trySend(reading)
            }

            override fun onAccuracyChanged(s: Sensor, newAccuracy: Int) {
                val acc = SensorAccuracy.fromAndroid(newAccuracy)
                accuracy = acc
                last?.let { trySend(it.withAccuracy(acc)) }
            }
        }
        val ok = try {
            manager.registerListener(listener, sensor, periodMicros, handler)
        } catch (e: RuntimeException) {
            // 个别 ROM 对受保护的传感器直接抛 SecurityException / IllegalStateException
            Log.w(TAG, "register $label threw", e)
            false
        }
        Log.i(TAG, "register $label ok=$ok periodUs=${effectivePeriodMicros(periodMicros, sensor.minDelay)}")
        if (!ok) {
            _status.value = SensorStatus.Unavailable(SensorUnavailable.REGISTER_FAILED)
            close()
            awaitClose()
            return@callbackFlow
        }
        _status.value = SensorStatus.Listening
        awaitClose {
            manager.unregisterListener(listener)
            Log.i(TAG, "unregister $label")
        }
    }
        // 回调线程不能被慢订阅者卡住：缓冲满了丢最旧的
        .buffer(capacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        // 上面整块（注册，以及 awaitClose 里的注销）在 registration 上执行；和 buffer 合成同一个通道，不多一层
        .flowOn(registration)

    private fun hasPermission(permission: SensorPermission?): Boolean =
        permission == null || permission.manifestPermissions.any {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    private companion object {
        const val TAG = "SensorSource"
    }
}

/**
 * [reading] 是不是比 [than] 新：换间隔时新旧两个监听器会收到同样的读数，靠时间戳认出已经发过的（[RateSharedFlow]）。
 *
 * 厂商私有的传感器时间戳不一定可靠，只看先后的话可能从此一条都发不出去，所以有两种也算新的：
 * 时间一样但数变了（时间戳不走）；早了 [MAX_OVERLAP_NANOS] 以上（换快慢时时钟从头来过）。
 * 后一种只有 [clockMayRestart] 时才算：标准传感器里「变了才报」的（光线、计步、接近），新的监听器一注册，系统就补发
 * 最近一条，时间戳还是原来的，早多久都可能；这时旧的监听器要是刚发过更新的，补发的那条就是旧的。
 */
internal fun isNewerReading(reading: SensorReading, than: SensorReading, clockMayRestart: Boolean): Boolean {
    val ahead = reading.timestampNanos - than.timestampNanos
    return ahead > 0 || (clockMayRestart && ahead < -MAX_OVERLAP_NANOS) ||
        (ahead == 0L && !reading.values.contentEquals(than.values))
}

/** 新旧两个监听器同时注册着的时间，往多了算：重复的读数最多早这么久。 */
private const val MAX_OVERLAP_NANOS = 10_000_000_000L

/**
 * 这个传感器实际用到的分量个数：三轴传感器用前三个；旋转向量还用第四个（w，有的话）；
 * 光线、气压、接近只用第一个。之后的分量（旋转向量的精度估计等）不看。
 */
internal fun usedAxisCount(id: DataSourceId, size: Int): Int {
    val used = when (id) {
        DataSourceId.ROTATION_VECTOR -> 4
        else -> id.axes.coerceAtLeast(1)
    }
    return minOf(used, size)
}

/**
 * 按类型说明决定检查几个分量：有 [DataSourceId] 的沿用 v0.0.1 的规则；其余标准类型检查有含义的那几个分量；
 * 厂商私有和不认识的类型不知道哪些分量有意义，检查整个数组。
 */
internal fun usedAxisCount(typeInfo: SensorTypeInfo?, size: Int): Int {
    typeInfo?.dataSource?.let { return usedAxisCount(it, size) }
    val known = typeInfo?.axes?.size ?: 0
    return if (known > 0) minOf(known, size) else size
}

/** 用到的分量是否全是有限值（没有 NaN、无穷大）。空数组算没有读数，返回 false。 */
internal fun hasFiniteUsedAxes(id: DataSourceId, values: FloatArray): Boolean =
    hasFiniteValues(values, usedAxisCount(id, values.size))

/** 前 [count] 个分量是否全是有限值。空数组算没有读数，返回 false。 */
internal fun hasFiniteValues(values: FloatArray, count: Int): Boolean {
    if (values.isEmpty()) return false
    for (i in 0 until minOf(count, values.size)) {
        if (!values[i].isFinite()) return false
    }
    return true
}
