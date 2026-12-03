package dev.toolbox.core.catalog

/**
 * 工具和数据源可能依赖的硬件或系统能力。启动时由 [dev.toolbox.core.source.HardwareProbe] 逐项检测。
 *
 * 屏幕这类每台手机都有的东西不列在这里。
 */
enum class Hardware {
    // SensorManager 里的传感器
    ACCELEROMETER,
    LINEAR_ACCELERATION,
    GRAVITY,
    GYROSCOPE,
    ROTATION_VECTOR,
    MAGNETOMETER,
    LIGHT,
    BAROMETER,
    PROXIMITY,
    STEP_COUNTER,

    // 声音
    MICROPHONE,
    SPEAKER,
    VIBRATOR,

    // 摄像头
    CAMERA,
    FLASH,

    /** ARCore。不引入 ARCore SDK，暂用系统的 camera.ar 特性近似判断。 */
    ARCORE,

    // 定位与无线
    GNSS,
    WIFI,
    WIFI_RTT,
    BLUETOOTH_LE,
    NFC,
    CONSUMER_IR,
    UWB,
    TELEPHONY,
    USB_HOST,
}

/**
 * 一条硬件要求：组内任一项存在即满足。例如水平仪「重力或加速度计」写成 `anyOf(GRAVITY, ACCELEROMETER)`。
 * 工具的全部要求都满足时才算本机支持。
 */
data class HardwareRequirement(val anyOf: Set<Hardware>) {
    init {
        require(anyOf.isNotEmpty()) { "空的硬件要求没有意义" }
    }

    fun isMetBy(present: Set<Hardware>): Boolean = anyOf.any { it in present }
}

fun anyOf(vararg hardware: Hardware) = HardwareRequirement(hardware.toSet())

fun needs(hardware: Hardware) = HardwareRequirement(setOf(hardware))
