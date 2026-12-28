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

    /** 机身上的激光测距传感器（飞行时间）。没有标准类型，只认得一种厂商私有的，见 `HardwareInventory.tof`。 */
    TOF,
    STEP_COUNTER,

    /** 系统传感器列表里至少有一个厂商私有传感器（类型编号 ≥ `Sensor.TYPE_DEVICE_PRIVATE_BASE`）。 */
    VENDOR_SENSORS,

    // 声音
    MICROPHONE,
    SPEAKER,
    VIBRATOR,

    // 摄像头
    /** 任意一个摄像头（前置也算）。 */
    CAMERA,

    /** 后置摄像头（`FEATURE_CAMERA`）。取色、色温、频闪检测都要它。 */
    BACK_CAMERA,

    /** 闪光灯（`FEATURE_CAMERA_FLASH`），「闪光」用；没有时用屏幕。 */
    FLASH,

    /**
     * ARCore。启动时只做不联网的判断：系统带 camera.ar 特性，或者已经装了 ARCore 服务。
     * 能不能真的用，AR 测量页再问 ARCore 自己（可能要联网），页面上说明「需要安装」或「本机不支持」。
     */
    ARCORE,

    // 定位与无线
    GNSS,
    WIFI,
    WIFI_RTT,
    BLUETOOTH_LE,

    /** 经典蓝牙（`FEATURE_BLUETOOTH`）：查找周围的经典蓝牙设备、把手机当蓝牙键鼠（HID 设备）。 */
    BLUETOOTH_CLASSIC,

    /** 蓝牙信道探测（系统特性 `android.hardware.bluetooth_le.channel_sounding`，Android 16、蓝牙 6.0 芯片）。 */
    BLUETOOTH_CS,
    NFC,

    /** NFC 主机卡模拟（`FEATURE_NFC_HOST_CARD_EMULATION`）：NFC 页的模拟、读卡器探测。 */
    NFC_HCE,
    CONSUMER_IR,
    UWB,
    TELEPHONY,
    USB_HOST,

    // 设备本体
    /** 系统报告的电池（`BatteryManager` 存在）。 */
    BATTERY,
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
