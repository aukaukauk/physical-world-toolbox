package dev.toolbox.core.source

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.Tool

/**
 * 本机有哪些硬件。启动时检测一次（[HardwareProbe]），之后不变。
 * 纯数据，可以在预览和单元测试里直接构造。
 */
data class HardwareInventory(val present: Set<Hardware>) {
    fun has(hardware: Hardware): Boolean = hardware in present

    fun has(source: DataSourceId): Boolean = source.hardware in present

    fun supports(tool: Tool): Boolean = tool.isSupportedOn(present)

    /** 本机实际有的数据层数据源，按数据层顺序。首页「数据源」一栏用它。 */
    val dataLayer: List<DataSourceId> get() = DataSourceId.dataLayer.filter { has(it) }

    companion object {
        /** 预览用：什么都有。 */
        val EVERYTHING = HardwareInventory(Hardware.entries.toSet())
    }
}

/** 传感器类硬件对应的 `Sensor.TYPE_*`。 */
internal object SensorTypes {
    val byHardware: Map<Hardware, Int> = mapOf(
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
}

/** 启动时检测硬件。只查系统声明，不打开任何硬件，不需要权限，耗时在毫秒级。 */
class HardwareProbe(private val context: Context) {

    fun probe(): HardwareInventory {
        val pm = context.packageManager
        val sensorManager = context.getSystemService(SensorManager::class.java)
        val present = mutableSetOf<Hardware>()

        for ((hardware, type) in SensorTypes.byHardware) {
            if (sensorManager?.getDefaultSensor(type) != null) present += hardware
        }

        fun feature(name: String, hardware: Hardware) {
            if (pm.hasSystemFeature(name)) present += hardware
        }
        feature(PackageManager.FEATURE_MICROPHONE, Hardware.MICROPHONE)
        feature(PackageManager.FEATURE_AUDIO_OUTPUT, Hardware.SPEAKER)
        feature(PackageManager.FEATURE_CAMERA_ANY, Hardware.CAMERA)
        feature(PackageManager.FEATURE_CAMERA_FLASH, Hardware.FLASH)
        feature(PackageManager.FEATURE_CAMERA_AR, Hardware.ARCORE)
        feature(PackageManager.FEATURE_LOCATION_GPS, Hardware.GNSS)
        feature(PackageManager.FEATURE_WIFI, Hardware.WIFI)
        feature(PackageManager.FEATURE_WIFI_RTT, Hardware.WIFI_RTT)
        feature(PackageManager.FEATURE_BLUETOOTH_LE, Hardware.BLUETOOTH_LE)
        feature(PackageManager.FEATURE_NFC, Hardware.NFC)
        feature(PackageManager.FEATURE_CONSUMER_IR, Hardware.CONSUMER_IR)
        feature(FEATURE_UWB, Hardware.UWB)
        feature(PackageManager.FEATURE_TELEPHONY, Hardware.TELEPHONY)
        feature(PackageManager.FEATURE_USB_HOST, Hardware.USB_HOST)

        if (hasVibrator()) present += Hardware.VIBRATOR

        Log.i(TAG, "present=${present.sortedBy { it.ordinal }}")
        return HardwareInventory(present)
    }

    private fun hasVibrator(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator?.hasVibrator() == true
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)?.hasVibrator() == true
        }

    private companion object {
        const val TAG = "HardwareProbe"

        // PackageManager.FEATURE_UWB 是 API 31 才有的常量，这里直接写字符串，minSdk 29 也能查
        const val FEATURE_UWB = "android.hardware.uwb"
    }
}
