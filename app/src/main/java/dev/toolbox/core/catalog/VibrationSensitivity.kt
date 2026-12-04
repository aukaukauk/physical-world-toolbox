package dev.toolbox.core.catalog

import android.hardware.Sensor
import dev.toolbox.core.permission.AppPermission

/**
 * 手机自己的振动马达会不会被这个数据源测到（只读的判定，触感的「安静」规则用它，见 `docs/design-system.md`「触感」）。
 *
 * 马达一动，加速度计、陀螺仪都能测到，麦克风能听到，磁力计也可能受线圈电流影响；由它们融合出来的
 * （重力、线性加速度、旋转向量、计步……）跟着受影响。光线、气压、距离、温湿度、卫星、无线信号、电池不受影响。
 *
 * 判定是「默认算敏感」：只有明确不受影响的传感器类型（[UNAFFECTED_SENSOR_TYPES]）和非传感器数据源才算不敏感。
 * 厂商私有、不认识的类型都算敏感，漏判的后果只是录制时少一下触感。
 */
object VibrationSensitivity {

    /** 不受振动马达影响的标准传感器类型。 */
    @Suppress("DEPRECATION")
    private val UNAFFECTED_SENSOR_TYPES: Set<Int> = setOf(
        Sensor.TYPE_LIGHT,
        Sensor.TYPE_PRESSURE,
        Sensor.TYPE_PROXIMITY,
        Sensor.TYPE_AMBIENT_TEMPERATURE,
        Sensor.TYPE_TEMPERATURE,
        Sensor.TYPE_RELATIVE_HUMIDITY,
        Sensor.TYPE_HEART_RATE,
        Sensor.TYPE_HEART_BEAT,
        Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT,
        SensorTypes.TYPE_HINGE_ANGLE,
        SensorTypes.TYPE_DYNAMIC_SENSOR_META,
    )

    /** 这个系统传感器类型的读数会不会被马达的振动污染。厂商私有和不认识的类型算会。 */
    fun sensorType(type: Int): Boolean = type !in UNAFFECTED_SENSOR_TYPES

    /** 这个数据源的读数会不会被马达的振动污染。 */
    fun source(id: DataSourceId): Boolean = when (id) {
        DataSourceId.MICROPHONE -> true
        // 一组厂商私有传感器，里面是什么不知道
        DataSourceId.VENDOR_SENSORS -> true
        else -> SensorTypes.typeOf(id)?.let(::sensorType) ?: false
    }

    /** 任意一个数据源的键。 */
    fun source(key: SourceKey): Boolean = when (key) {
        is SourceKey.Builtin -> source(key.id)
        is SourceKey.Sensor -> sensorType(key.type)
    }

    /**
     * 这个工具是不是「敏感工具」：目录里声明的数据源（[Tool.sources]）有一个会被振动污染，或者要用麦克风。
     * 敏感工具录制期间不出任何触感。
     */
    fun tool(tool: Tool): Boolean =
        tool.sources.any(::source) || AppPermission.MICROPHONE in tool.permissions
}
