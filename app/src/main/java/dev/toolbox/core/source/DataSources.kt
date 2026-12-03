package dev.toolbox.core.source

import android.content.Context
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.source.gnss.GnssStatusSource
import dev.toolbox.core.source.location.LocationSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/**
 * 全部数据源的入口，整个 app 一份（在 [dev.toolbox.core.AppContainer] 里）。
 * 同一个数据源永远是同一个对象，所以多个页面订阅时共享一次硬件注册。
 *
 * 本机没有的硬件对应的数据源返回 null：页面据此隐藏，不要自己再查 SensorManager。
 */
class DataSources(
    context: Context,
    val hardware: HardwareInventory,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) {
    private val sensorManager = context.getSystemService(SensorManager::class.java)

    // 传感器回调都在这条线程上，不占主线程
    private val sensorHandler: Handler by lazy {
        Handler(HandlerThread("sensors").apply { start() }.looper)
    }

    private val sensors: Map<DataSourceId, SensorSource> = buildMap {
        for (id in SENSOR_SOURCES) {
            val type = SensorTypes.byHardware.getValue(id.hardware)
            val sensor = sensorManager?.getDefaultSensor(type) ?: continue
            if (!hardware.has(id.hardware)) continue
            put(id, SensorSource(id, sensorManager, sensor, sensorHandler, foreground, scope))
        }
    }

    /** 九种传感器之一；本机没有返回 null。 */
    fun sensor(id: DataSourceId): SensorSource? = sensors[id]

    /** 麦克风；本机没有返回 null。目前是占位实现，见 [MicrophoneSource]。 */
    val microphone: MicrophoneSource? =
        if (hardware.has(Hardware.MICROPHONE)) MicrophoneSource(context, foreground, scope) else null

    /** GNSS 状态（卫星列表）；本机没有返回 null。目前是占位实现，见 [GnssStatusSource]。 */
    val gnssStatus: GnssStatusSource? =
        if (hardware.has(Hardware.GNSS)) GnssStatusSource(context, foreground, scope) else null

    /** 位置：一次性大致位置和持续卫星定位。网络定位不依赖 GNSS 硬件，所以总是存在。 */
    val location: LocationSource = LocationSource(context, foreground, scope)

    /** 按 id 取任意数据源；没有实现或本机没有返回 null。 */
    fun get(id: DataSourceId): DataSource<Reading>? = when (id) {
        DataSourceId.MICROPHONE -> microphone
        DataSourceId.GNSS -> gnssStatus
        else -> sensors[id]
    }

    /** 本机实际有的数据层数据源，按数据层顺序。 */
    val available: List<DataSourceId> get() = hardware.dataLayer

    companion object {
        /** 由 [SensorSource] 实现的九种传感器。 */
        val SENSOR_SOURCES: List<DataSourceId> = listOf(
            DataSourceId.ACCELEROMETER,
            DataSourceId.LINEAR_ACCELERATION,
            DataSourceId.GRAVITY,
            DataSourceId.GYROSCOPE,
            DataSourceId.ROTATION_VECTOR,
            DataSourceId.MAGNETIC_FIELD,
            DataSourceId.LIGHT,
            DataSourceId.PRESSURE,
            DataSourceId.PROXIMITY,
        )
    }
}
