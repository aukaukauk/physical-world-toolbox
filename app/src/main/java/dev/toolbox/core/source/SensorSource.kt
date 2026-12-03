package dev.toolbox.core.source

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.util.Log
import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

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

/** 系统怎么上报这个传感器的读数。「变了才报」的传感器在读数不变时没有新读数，实测采样率为空。 */
enum class ReportingMode { CONTINUOUS, ON_CHANGE, ONE_SHOT, SPECIAL }

/**
 * 一条传感器读数。
 *
 * @property values 系统给的原始数组的拷贝，长度随传感器不同（三轴是 3，旋转向量 4 或 5，光线 / 气压 / 接近是 1）。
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
    /** 本 app 向系统请求的采样间隔（微秒）。 */
    val requestedPeriodMicros: Int,
) : SourceInfo {
    companion object {
        fun from(sensor: Sensor, requestedPeriodMicros: Int) = SensorHardwareInfo(
            name = sensor.name.orEmpty(),
            vendor = sensor.vendor.orEmpty(),
            version = sensor.version,
            maximumRange = sensor.maximumRange,
            resolution = sensor.resolution,
            powerMilliAmps = sensor.power,
            minDelayMicros = sensor.minDelay,
            reportingMode = when (sensor.reportingMode) {
                Sensor.REPORTING_MODE_CONTINUOUS -> ReportingMode.CONTINUOUS
                Sensor.REPORTING_MODE_ON_CHANGE -> ReportingMode.ON_CHANGE
                Sensor.REPORTING_MODE_ONE_SHOT -> ReportingMode.ONE_SHOT
                else -> ReportingMode.SPECIAL
            },
            isWakeUp = sensor.isWakeUpSensor,
            requestedPeriodMicros = requestedPeriodMicros,
        )
    }
}

/**
 * `SensorManager` 里的一个传感器。由 [DataSources] 创建，不要自己 new。
 *
 * 采样间隔固定为 [samplingPeriodMicros]（默认 SENSOR_DELAY_GAME，约 50 Hz），所有订阅者共用。
 * 以后要按订阅者需求调高（振动频谱），在这里改成「取所有订阅者要求的最快值」。
 */
class SensorSource internal constructor(
    override val id: DataSourceId,
    private val manager: SensorManager,
    private val sensor: Sensor,
    private val handler: Handler,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
    private val samplingPeriodMicros: Int = SensorManager.SENSOR_DELAY_GAME,
) : DataSource<SensorReading> {

    override val info: SensorHardwareInfo = SensorHardwareInfo.from(sensor, samplingPeriodMicros)

    override val readings: SharedFlow<SensorReading> = callbackFlow {
        val meter = SampleRateMeter()
        var accuracy: SensorAccuracy? = null
        var last: SensorReading? = null
        var dropped = 0
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                // 个别驱动偶尔给出 NaN / 无穷大：整条丢掉，后面的计算和格式化不会碰到
                if (!hasFiniteUsedAxes(id, event.values)) {
                    if (dropped++ == 0) Log.w(TAG, "$id 读数含非有限值，丢弃：${event.values.joinToString()}")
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
        val ok = manager.registerListener(listener, sensor, samplingPeriodMicros, handler)
        Log.i(TAG, "register $id ok=$ok")
        awaitClose {
            manager.unregisterListener(listener)
            Log.i(TAG, "unregister $id")
        }
    }
        // 回调线程不能被慢订阅者卡住：缓冲满了丢最旧的
        .buffer(capacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        .shareWhileForeground(foreground, scope)

    private companion object {
        const val TAG = "SensorSource"
    }
}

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

/** 用到的分量是否全是有限值（没有 NaN、无穷大）。空数组算没有读数，返回 false。 */
internal fun hasFiniteUsedAxes(id: DataSourceId, values: FloatArray): Boolean {
    if (values.isEmpty()) return false
    for (i in 0 until usedAxisCount(id, values.size)) {
        if (!values[i].isFinite()) return false
    }
    return true
}
