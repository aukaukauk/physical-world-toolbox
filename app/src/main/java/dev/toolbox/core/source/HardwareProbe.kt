package dev.toolbox.core.source

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.Tool

/**
 * 本机有哪些硬件。启动时检测一次（[HardwareProbe]），之后不变。
 * 纯数据，可以在预览和单元测试里直接构造。
 *
 * @property sensors 系统传感器列表去重后的清单（「数据源」页签、全传感器列表用），规则见 [SensorListing]。
 *   只是静态信息，拿到清单不会打开任何传感器；读数要按项的 [SensorEntry.key] 去 `DataSources.sensor(key)` 订阅。
 * @property rawSensorCount 去重前系统列表里的传感器个数（唤醒 / 非唤醒算两个）。
 */
data class HardwareInventory(
    val present: Set<Hardware>,
    val sensors: List<SensorEntry> = emptyList(),
    val rawSensorCount: Int = sensors.size,
) {
    fun has(hardware: Hardware): Boolean = hardware in present

    fun has(source: DataSourceId): Boolean = source.hardware in present

    fun supports(tool: Tool): Boolean = tool.isSupportedOn(present)

    /** 本机实际有的数据层数据源，按数据层顺序。v0.0.1 首页「数据源」一栏用它。 */
    val dataLayer: List<DataSourceId> get() = DataSourceId.dataLayer.filter { has(it) }

    /**
     * 新稿首页「数据源」页签的行（[DataSourceId.homeList] 里本机有的）。
     * 其中 [DataSourceId.pending] 的只显示名称和「待做」。
     */
    val homeSources: List<DataSourceId> get() = DataSourceId.homeList.filter { has(it) }

    /** 清单里有几项（全传感器列表头部的大数字）。 */
    val sensorCount: Int get() = sensors.size

    /** 厂商私有传感器（「其中 N 个是厂商私有」，以及 [DataSourceId.VENDOR_SENSORS] 那一行的个数）。 */
    val vendorSensors: List<SensorEntry> get() = sensors.filter { it.isVendorPrivate }

    val vendorSensorCount: Int get() = sensors.count { it.isVendorPrivate }

    /** 光线传感器的原始数据（厂商私有，偏绿、偏红、偏蓝和全光分开给）；多数手机没有。唤醒、不唤醒的都有时用不唤醒的。 */
    val rawLight: SensorEntry?
        get() = sensors.filter { it.stringType.endsWith(RAW_LIGHT_TYPE) }.minByOrNull { if (it.isWakeUp) 1 else 0 }

    /** 机身背面的环境光传感器（厂商私有，第一个数是照度，单位 lx）。类型名对得上才认；多数手机没有。 */
    val backLight: SensorEntry?
        get() = sensors.filter { it.stringType == BACK_LIGHT_TYPE && it.subscribable }.minByOrNull { if (it.isWakeUp) 1 else 0 }

    /** 机身的激光测距传感器（厂商私有，数组含义是对照实测推断的，所以只认这一种类型名）；多数手机没有。 */
    val tof: SensorEntry?
        get() = sensors.filter { it.stringType == TOF_TYPE && it.subscribable }.minByOrNull { if (it.isWakeUp) 1 else 0 }

    /** 只在变化时上报的个数（「N 个只在变化时上报」）。 */
    val onChangeSensorCount: Int get() = sensors.count { it.reportsOnChange }

    /** 按键找清单里的一项；找不到（非传感器的数据源、本机没有）返回 null。 */
    fun sensorEntry(key: SourceKey): SensorEntry? = sensors.firstOrNull { it.key == key }

    companion object {
        /** 厂商给原始光线数据起的类型名，前面是厂商自己的前缀。 */
        private const val RAW_LIGHT_TYPE = ".ambientlight.raw"

        private const val BACK_LIGHT_TYPE = "xiaomi.sensor.back_lux"

        private const val TOF_TYPE = "xiaomi.sensor.tof"

        /** 预览用：什么都有（传感器清单为空，需要时自己构造 [SensorEntry]）。 */
        val EVERYTHING = HardwareInventory(Hardware.entries.toSet())
    }
}

/** 传感器类硬件对应的 `Sensor.TYPE_*`。 */
internal val SENSOR_HARDWARE: Map<Hardware, Int> = mapOf(
    Hardware.ACCELEROMETER to Sensor.TYPE_ACCELEROMETER,
    Hardware.LINEAR_ACCELERATION to Sensor.TYPE_LINEAR_ACCELERATION,
    Hardware.GRAVITY to Sensor.TYPE_GRAVITY,
    Hardware.GYROSCOPE to Sensor.TYPE_GYROSCOPE,
    Hardware.ROTATION_VECTOR to Sensor.TYPE_ROTATION_VECTOR,
    Hardware.MAGNETOMETER to Sensor.TYPE_MAGNETIC_FIELD,
    Hardware.LIGHT to Sensor.TYPE_LIGHT,
    Hardware.BAROMETER to Sensor.TYPE_PRESSURE,
    Hardware.PROXIMITY to Sensor.TYPE_PROXIMITY,
    Hardware.STEP_COUNTER to Sensor.TYPE_STEP_COUNTER,
)

/**
 * 工具页、数据源详情页的传感器采样间隔：[MAX_REFRESH_HZ]（60 Hz）一条，16667 µs，界面每次刷新都有新读数。
 * 最快间隔比这慢的传感器（气压计常见 25 Hz）按自己的最快间隔跑；「变了才报」的传感器照旧变了才报，这个间隔只是上限。
 * 硬件可能按自己支持的档位取整、给得比请求的快一些，界面每帧只取最新一条（见 [perFrame]），不会多画。
 * 这个间隔不到 200 Hz，用不着 `HIGH_SAMPLING_RATE_SENSORS`（清单里声明它，是给振动频谱的「高采样」档用的）。
 * 硬件信息里的「请求的间隔」按它换算（[effectivePeriodMicros]）：数据源详情页打开时一定按这个间隔注册（见 [SensorSource]）。
 */
internal const val SENSOR_PERIOD_MICROS = 16_667

/**
 * 一屏显示很多读数的页面（首页、分类页、数据源列表）订阅时请求的间隔：66667 µs，约 15 Hz，和 `SENSOR_DELAY_UI` 一样。
 * 这些页面按 [LIST_REFRESH_HZ]（10 Hz）刷新，15 Hz 的读数够用。同一个传感器还有别的页面按 60 Hz 订阅时按快的注册。
 */
internal const val LIST_SENSOR_PERIOD_MICROS = 66_667

/**
 * 实际请求到的间隔（微秒）：`registerListener` 的间隔参数（0–3 是 `SENSOR_DELAY_*` 常量，更大的数本身就是微秒）
 * 和传感器的最快间隔（[minDelayMicros]，「变了才报」的是 0）里较慢的那个。系统不会比传感器的最快间隔更快。
 */
internal fun effectivePeriodMicros(samplingPeriod: Int, minDelayMicros: Int): Int {
    val asked = when (samplingPeriod) {
        SensorManager.SENSOR_DELAY_FASTEST -> 0
        SensorManager.SENSOR_DELAY_GAME -> 20_000
        SensorManager.SENSOR_DELAY_UI -> 66_667
        SensorManager.SENSOR_DELAY_NORMAL -> 200_000
        else -> samplingPeriod
    }
    return maxOf(asked, minDelayMicros.coerceAtLeast(0))
}

/**
 * 系统传感器列表转成纯数据。[HardwareProbe] 和 [DataSources] 都用它，保证两边算出的键一致。
 * 只读系统声明，不注册任何传感器。
 */
internal fun SensorManager.rawSensors(): Pair<List<Sensor>, List<RawSensor>> {
    val all = getSensorList(Sensor.TYPE_ALL).orEmpty()
    // getDefaultSensor 返回的就是列表里的那个对象（系统内部同一份缓存），用身份比较找出默认实例
    val defaults = all.map { it.type }.distinct().mapNotNull { getDefaultSensor(it) }
    val raw = all.map { s ->
        RawSensor(
            type = s.type,
            stringType = s.stringType.orEmpty(),
            name = s.name.orEmpty(),
            vendor = s.vendor.orEmpty(),
            isWakeUp = s.isWakeUpSensor,
            reportingMode = ReportingMode.fromAndroid(s.reportingMode),
            isDefault = defaults.any { it === s },
            info = SensorHardwareInfo.from(s, SENSOR_PERIOD_MICROS),
        )
    }
    return all to raw
}

/** 启动时检测硬件。只查系统声明，不打开任何硬件，不需要权限，耗时在毫秒级。 */
class HardwareProbe(private val context: Context) {

    fun probe(): HardwareInventory {
        val pm = context.packageManager
        val sensorManager = context.getSystemService(SensorManager::class.java)
        val present = mutableSetOf<Hardware>()

        for ((hardware, type) in SENSOR_HARDWARE) {
            if (sensorManager?.getDefaultSensor(type) != null) present += hardware
        }
        val raw = sensorManager?.rawSensors()?.second.orEmpty()
        val sensors = SensorListing.build(raw)
        if (sensors.any { it.isVendorPrivate }) present += Hardware.VENDOR_SENSORS
        if (HardwareInventory(emptySet(), sensors).tof != null) present += Hardware.TOF

        fun feature(name: String, hardware: Hardware) {
            if (pm.hasSystemFeature(name)) present += hardware
        }
        feature(PackageManager.FEATURE_MICROPHONE, Hardware.MICROPHONE)
        feature(PackageManager.FEATURE_AUDIO_OUTPUT, Hardware.SPEAKER)
        feature(PackageManager.FEATURE_CAMERA_ANY, Hardware.CAMERA)
        feature(PackageManager.FEATURE_CAMERA, Hardware.BACK_CAMERA)
        feature(PackageManager.FEATURE_CAMERA_FLASH, Hardware.FLASH)
        // 系统的 camera.ar 特性只有一部分支持 ARCore 的手机带；已经装了 ARCore 服务的也算有。
        // 两样都没有的手机也可能支持，但那要联网问 ARCore 才知道，启动时不查，按没有算。
        if (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_AR) || hasPackage(pm, ARCORE_PACKAGE)) {
            present += Hardware.ARCORE
        }
        feature(PackageManager.FEATURE_LOCATION_GPS, Hardware.GNSS)
        feature(PackageManager.FEATURE_WIFI, Hardware.WIFI)
        feature(PackageManager.FEATURE_WIFI_RTT, Hardware.WIFI_RTT)
        feature(PackageManager.FEATURE_BLUETOOTH_LE, Hardware.BLUETOOTH_LE)
        feature(PackageManager.FEATURE_BLUETOOTH, Hardware.BLUETOOTH_CLASSIC)
        feature(FEATURE_BLUETOOTH_CS, Hardware.BLUETOOTH_CS)
        feature(PackageManager.FEATURE_NFC, Hardware.NFC)
        feature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION, Hardware.NFC_HCE)
        feature(PackageManager.FEATURE_CONSUMER_IR, Hardware.CONSUMER_IR)
        feature(FEATURE_UWB, Hardware.UWB)
        feature(PackageManager.FEATURE_TELEPHONY, Hardware.TELEPHONY)
        feature(PackageManager.FEATURE_USB_HOST, Hardware.USB_HOST)

        if (hasVibrator()) present += Hardware.VIBRATOR
        if (context.getSystemService(BatteryManager::class.java) != null) present += Hardware.BATTERY

        Log.i(TAG, "present=${present.sortedBy { it.ordinal }}")
        Log.i(
            TAG,
            "sensors raw=${raw.size} listed=${sensors.size} vendor=${sensors.count { it.isVendorPrivate }} " +
                "onChange=${sensors.count { it.reportsOnChange }}",
        )
        sensors.forEach { e ->
            Log.d(
                TAG,
                "  ${e.key.encode()} type=${e.type} ${e.stringType} \"${e.name}\" ${e.vendor} " +
                    "${e.reportingMode} wake=${e.isWakeUp} pair=${e.hasWakeUpVariant} known=${e.typeInfo != null}",
            )
        }
        return HardwareInventory(present, sensors, raw.size)
    }

    private fun hasVibrator(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator?.hasVibrator() == true
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)?.hasVibrator() == true
        }

    /** 这个包装了没有。只能问清单 `<queries>` 里列了的包（ARCore 的包由它的 SDK 列进去了）。 */
    private fun hasPackage(pm: PackageManager, name: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(name, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(name, 0)
        }
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private companion object {
        const val TAG = "HardwareProbe"

        /** 「Google Play Services for AR」的包名。 */
        const val ARCORE_PACKAGE = "com.google.ar.core"

        // PackageManager.FEATURE_UWB 是 API 31 才有的常量，这里直接写字符串，minSdk 29 也能查
        const val FEATURE_UWB = "android.hardware.uwb"

        // PackageManager.FEATURE_BLUETOOTH_LE_CHANNEL_SOUNDING 是 API 36 才有的常量，照 FEATURE_UWB 直接写字符串
        const val FEATURE_BLUETOOTH_CS = "android.hardware.bluetooth_le.channel_sounding"
    }
}

/** 默认实例的类型编号，给 [DataSources] 用。 */
internal fun DataSourceId.sensorType(): Int? = SensorTypes.typeOf(this)
