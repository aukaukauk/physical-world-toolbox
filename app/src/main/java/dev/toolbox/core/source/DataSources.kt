package dev.toolbox.core.source

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.source.battery.BatterySource
import dev.toolbox.core.source.bluetooth.BluetoothScanSource
import dev.toolbox.core.source.cellular.CellularSource
import dev.toolbox.core.source.gnss.GnssMeasurementSource
import dev.toolbox.core.source.gnss.GnssStatusSource
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.source.wifi.WifiSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.plus

/**
 * 全部数据源的入口，整个 app 一份（在 [dev.toolbox.core.AppContainer] 里）。
 * 同一个数据源永远是同一个对象，所以多个页面订阅时共享一次硬件注册。
 *
 * 本机没有的硬件对应的数据源返回 null：页面据此隐藏，不要自己再查 SensorManager。
 *
 * 传感器数据源是**用到才创建**的：系统列表里可能有几十个传感器，清单（[HardwareInventory.sensors]）只是静态信息，
 * 只有页面按键调用 [sensor] 并订阅 [SensorSource.readings] 时才会注册那一个传感器。
 * 麦克风、定位这些也一样：光是把对象建出来就要问好几个系统服务（音频设备、蓝牙、定位），启动时一个都用不上。
 */
class DataSources(
    private val context: Context,
    val hardware: HardwareInventory,
    private val foreground: StateFlow<Boolean>,
    private val scope: CoroutineScope,
    /** 每个数据源开不开硬件都问它：在前台，或者正在录这个数据源。 */
    private val gate: SourceGate = SourceGate(foreground, scope),
    system: SystemSensors = SystemSensors.read(context),
) {
    private val sensorManager = context.getSystemService(SensorManager::class.java)

    // 传感器回调都在这条线程上，不占主线程；共享流的分发、页面的平滑也在这条线程上（见 SensorThread）
    private val sensorHandler = Handler(HandlerThread("sensors").apply { start() }.looper)
    private val sensorDispatcher = sensorHandler.asCoroutineDispatcher("sensors").immediate.also { SensorThread.dispatcher = it }

    // 全部传感器的注册和注销排成一队，一次一个（见 SensorSource 的 registration 参数）。
    // 注册会阻塞到驱动开好传感器，所以放在 IO 上，不占 Default 的计算线程，也不挡读数回调
    private val sensorRegistration = Dispatchers.IO.limitedParallelism(1, "sensor-registration")

    /**
     * 每个系统传感器实例的键 → 系统对象。和 [HardwareProbe] 用同一份清单、同一个函数生成键，两边一致。
     * 已知类型的默认实例另外以 [SourceKey.Builtin] 登记，指向同一个对象。
     */
    private val registry: Map<SourceKey, Sensor> = buildMap {
        val manager = sensorManager ?: return@buildMap
        val keys = SensorListing.instanceKeys(system.raw)
        system.sensors.forEachIndexed { i, sensor -> put(keys[i], sensor) }
        for (id in DataSourceId.entries) {
            val type = id.sensorType() ?: continue
            if (!hardware.has(id.hardware)) continue
            manager.getDefaultSensor(type)?.let { default ->
                put(SourceKey.Builtin(id), default)
            }
        }
    }

    /** 已经创建的传感器数据源，按系统对象（身份）共享：Builtin 键和它的实例键拿到的是同一个。 */
    private val created = ConcurrentHashMap<SensorIdentity, SensorSource>()

    private class SensorIdentity(val sensor: Sensor) {
        override fun equals(other: Any?) = other is SensorIdentity && other.sensor === sensor
        override fun hashCode() = System.identityHashCode(sensor)
    }

    /** 九种传感器（和计步）之一的默认实例；本机没有返回 null。 */
    fun sensor(id: DataSourceId): SensorSource? = sensor(SourceKey.Builtin(id))

    /**
     * 任意一个传感器（键来自 [HardwareInventory.sensors] 或导航参数）。本机没有、键不对、
     * 或者是非传感器的数据源时返回 null。一次性触发的传感器也会返回，但它的
     * [SensorSource.status] 是「只列出不订阅」，[SensorSource.readings] 不会发出读数。
     */
    fun sensor(key: SourceKey): SensorSource? {
        val manager = sensorManager ?: return null
        val sensor = registry[key] ?: return null
        return created.getOrPut(SensorIdentity(sensor)) {
            // 已知类型的默认实例用 Builtin 键，其余用实例键；同一对象无论用哪个键先取到，键都一样
            val canonical = registry.entries.firstOrNull { it.key is SourceKey.Builtin && it.value === sensor }?.key
                ?: key
            SensorSource(
                key = canonical,
                typeInfo = SensorTypes.of(sensor.type, sensor.stringType.orEmpty()),
                context = context.applicationContext,
                manager = manager,
                sensor = sensor,
                handler = sensorHandler,
                foreground = gate.of(canonical),
                scope = scope + sensorDispatcher,
                samplingPeriodMicros = SENSOR_PERIOD_MICROS,
                registration = sensorRegistration,
            )
        }
    }

    /** 麦克风；本机没有返回 null。 */
    val microphone: MicrophoneSource? by lazy {
        if (hardware.has(Hardware.MICROPHONE)) MicrophoneSource(context, gate.of(DataSourceId.MICROPHONE.key), scope) else null
    }

    /** GNSS 状态（卫星列表）；本机没有返回 null。 */
    val gnssStatus: GnssStatusSource? by lazy {
        if (hardware.has(Hardware.GNSS)) GnssStatusSource(context, gate.of(DataSourceId.GNSS.key), scope) else null
    }

    /** 位置：一次性大致位置和持续卫星定位。网络定位不依赖 GNSS 硬件，所以总是存在。没有自己的键，和卫星状态一起开关。 */
    val location: LocationSource by lazy { LocationSource(context, gate.of(DataSourceId.GNSS.key), scope) }

    /** 电池（电流、电压、温度……）；本机没有返回 null。 */
    val battery: BatterySource? by lazy {
        if (hardware.has(Hardware.BATTERY)) BatterySource(context, gate.of(DataSourceId.BATTERY.key), scope) else null
    }

    /** 当前 Wi-Fi 连接；本机没有 Wi-Fi 返回 null。 */
    val wifi: WifiSource? by lazy {
        if (hardware.has(Hardware.WIFI)) WifiSource(context, gate.of(DataSourceId.WIFI.key), scope) else null
    }

    /** 蜂窝小区；本机没有蜂窝网络返回 null。 */
    val cellular: CellularSource? by lazy {
        if (hardware.has(Hardware.TELEPHONY)) CellularSource(context, gate.of(DataSourceId.CELLULAR.key), scope) else null
    }

    /** GNSS 原始观测量；本机没有 GNSS 返回 null。有 GNSS 但芯片不提供观测量时照样存在，由它的状态说明。 */
    val gnssMeasurements: GnssMeasurementSource? by lazy {
        if (hardware.has(Hardware.GNSS)) GnssMeasurementSource(context, gate.of(DataSourceId.GNSS_MEASUREMENTS.key), scope) else null
    }

    /** 蓝牙（BLE 扫描）；本机没有 BLE 返回 null。 */
    val bluetooth: BluetoothScanSource? by lazy {
        if (hardware.has(Hardware.BLUETOOTH_LE)) BluetoothScanSource(context, gate.of(DataSourceId.BLUETOOTH.key), scope) else null
    }

    /** 按 id 取任意数据源；没有实现、这一轮不接（[DataSourceId.pending]）或本机没有返回 null。 */
    fun get(id: DataSourceId): DataSource<Reading>? = when (id) {
        DataSourceId.MICROPHONE -> microphone
        DataSourceId.GNSS -> gnssStatus
        DataSourceId.BATTERY -> battery
        DataSourceId.WIFI -> wifi
        DataSourceId.CELLULAR -> cellular
        DataSourceId.GNSS_MEASUREMENTS -> gnssMeasurements
        DataSourceId.BLUETOOTH -> bluetooth
        else -> if (id.pending) null else sensor(id)
    }

    /** 按键取任意数据源。 */
    fun get(key: SourceKey): DataSource<Reading>? = when (key) {
        is SourceKey.Builtin -> get(key.id)
        is SourceKey.Sensor -> sensor(key)
    }

    /** 本机实际有的数据层数据源，按数据层顺序。 */
    val available: List<DataSourceId> get() = hardware.dataLayer

    companion object {
        /** v0.0.1 起有详情页的九种传感器。 */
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
