package dev.toolbox.core.catalog

import androidx.annotation.StringRes
import dev.toolbox.R

/**
 * 数据层里的一个数据源。工具目录用它声明「读哪些数据」，数据源详情页按它路由。
 *
 * @property category 详情页主读数区和首页圆点用哪个分类的颜色。
 * @property hardware 依赖的硬件，不存在时这个数据源不出现。
 * @property unit 主读数的单位；没有单位（如旋转向量）为 null。
 * @property axes 数值有几个分量：3 表示三轴（显示三轴 + 合成值），1 表示单值，0 表示不是数值型（麦克风、GNSS 等）。
 * @property reference 详情页的一句物理参照；没有为 null。
 * @property hasDetailPage v0.0.1 是否做了详情页（九种传感器 + 麦克风）。其余的只供工具目录引用。
 */
enum class DataSourceId(
    val category: Category,
    val hardware: Hardware,
    @StringRes val title: Int,
    @StringRes val unit: Int?,
    val axes: Int,
    @StringRes val reference: Int?,
    val hasDetailPage: Boolean,
) {
    ACCELEROMETER(
        Category.MOTION, Hardware.ACCELEROMETER, R.string.source_accelerometer,
        R.string.unit_m_s2, 3, R.string.source_accelerometer_reference, true,
    ),
    LINEAR_ACCELERATION(
        Category.MOTION, Hardware.LINEAR_ACCELERATION, R.string.source_linear_acceleration,
        R.string.unit_m_s2, 3, R.string.source_linear_acceleration_reference, true,
    ),
    GRAVITY(
        Category.MOTION, Hardware.GRAVITY, R.string.source_gravity,
        R.string.unit_m_s2, 3, R.string.source_gravity_reference, true,
    ),
    GYROSCOPE(
        Category.MOTION, Hardware.GYROSCOPE, R.string.source_gyroscope,
        R.string.unit_rad_s, 3, R.string.source_gyroscope_reference, true,
    ),
    ROTATION_VECTOR(
        Category.MOTION, Hardware.ROTATION_VECTOR, R.string.source_rotation_vector,
        null, 3, R.string.source_rotation_vector_reference, true,
    ),
    MAGNETIC_FIELD(
        Category.POSITION, Hardware.MAGNETOMETER, R.string.source_magnetic_field,
        R.string.unit_micro_tesla, 3, R.string.source_magnetic_field_reference, true,
    ),
    LIGHT(
        Category.LIGHT_COLOR, Hardware.LIGHT, R.string.source_light,
        R.string.unit_lux, 1, R.string.source_light_reference, true,
    ),
    PRESSURE(
        Category.POSITION, Hardware.BAROMETER, R.string.source_pressure,
        R.string.unit_hpa, 1, R.string.source_pressure_reference, true,
    ),
    PROXIMITY(
        Category.DEVICE, Hardware.PROXIMITY, R.string.source_proximity,
        R.string.unit_cm, 1, R.string.source_proximity_reference, true,
    ),
    MICROPHONE(
        Category.SOUND, Hardware.MICROPHONE, R.string.source_microphone,
        R.string.unit_dbfs, 0, R.string.source_microphone_reference, true,
    ),

    // 以下数据源 v0.0.1 还没有详情页，只供工具目录引用
    GNSS(Category.POSITION, Hardware.GNSS, R.string.source_gnss, null, 0, null, false),
    CELLULAR(Category.WIRELESS, Hardware.TELEPHONY, R.string.source_cellular, null, 0, null, false),
    WIFI(Category.WIRELESS, Hardware.WIFI, R.string.source_wifi, null, 0, null, false),
    BLUETOOTH(Category.WIRELESS, Hardware.BLUETOOTH_LE, R.string.source_bluetooth, null, 0, null, false),
    STEP_COUNTER(Category.MOTION, Hardware.STEP_COUNTER, R.string.source_step_counter, null, 1, null, false),
    ;

    companion object {
        /** 数据层列表的顺序（首页「数据源」一栏）：只含有详情页的。是否出现还要看本机硬件。 */
        val dataLayer: List<DataSourceId> = entries.filter { it.hasDetailPage }
    }
}
