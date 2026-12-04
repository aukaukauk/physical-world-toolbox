package dev.toolbox.core.catalog

import androidx.annotation.StringRes
import dev.toolbox.R

/**
 * 数据层里有名字的数据源。工具目录用它声明「读哪些数据」，首页、分类页「背后的数据源」按它列出。
 *
 * 系统传感器列表里的其余传感器（未校准、游戏旋转向量、厂商私有……）不在这里，用 [SourceKey.Sensor] 表示，
 * 类型的中文名、单位、轴的含义见 [SensorTypes]。
 *
 * @property category 详情页主读数区和首页圆点用哪个分类的颜色。
 * @property hardware 依赖的硬件，不存在时这个数据源不出现。
 * @property title 详情页标题。
 * @property shortTitle 首页数据源列表里的短名称（新稿里「光线传感器」在列表里写作「光线」）。
 * @property unit 主读数的单位；没有单位（如旋转向量）为 null。
 * @property axes 数值有几个分量：3 表示三轴（显示三轴 + 合成值），1 表示单值，0 表示不是数值型（麦克风、GNSS 等）。
 * @property reference 详情页的一句物理参照；没有为 null。
 * @property hasDetailPage v0.0.1 是否做了详情页（九种传感器 + 麦克风）。
 * @property pending 目录里留着的「待做」开关：标了的数据源列表里只显示名称并标「待做」，
 *   不订阅、不申请权限，`DataSources.get` 返回 null。
 */
enum class DataSourceId(
    val category: Category,
    val hardware: Hardware,
    @StringRes val title: Int,
    @StringRes val unit: Int?,
    val axes: Int,
    @StringRes val reference: Int?,
    val hasDetailPage: Boolean,
    @StringRes val shortTitle: Int = title,
    val pending: Boolean = false,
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
        shortTitle = R.string.source_light_short,
    ),
    PRESSURE(
        Category.POSITION, Hardware.BAROMETER, R.string.source_pressure,
        R.string.unit_hpa, 1, R.string.source_pressure_reference, true,
    ),
    PROXIMITY(
        Category.DEVICE, Hardware.PROXIMITY, R.string.source_proximity,
        R.string.unit_cm, 1, R.string.source_proximity_reference, true,
        shortTitle = R.string.source_proximity_short,
    ),
    MICROPHONE(
        Category.SOUND, Hardware.MICROPHONE, R.string.source_microphone,
        R.string.unit_dbfs, 0, R.string.source_microphone_reference, true,
    ),

    // 以下数据源没有 v0.0.1 的详情页
    /** 卫星定位（`GnssStatus` 卫星列表、定位结果）。GPS、天空图等工具读它。 */
    GNSS(Category.POSITION, Hardware.GNSS, R.string.source_gnss, null, 0, null, false),

    /** 计步传感器。读数需要「身体活动」权限，这一轮不申请，订阅时报告需要权限。 */
    STEP_COUNTER(
        Category.MOTION, Hardware.STEP_COUNTER, R.string.source_step_counter,
        R.string.unit_steps, 1, null, false,
    ),

    // 以下是非传感器数据源。标 pending 的还没接入，只有名称和单位，标「待做」
    /** GNSS 原始观测量（`GnssMeasurementsEvent`）：每个历元每颗卫星每个频点一条。首页读数是每历元的条数。 */
    GNSS_MEASUREMENTS(
        Category.POSITION, Hardware.GNSS, R.string.source_gnss_measurements,
        R.string.unit_entries, 0, R.string.source_gnss_measurements_reference, false,
        shortTitle = R.string.source_gnss_measurements_short,
    ),

    /** 蜂窝小区：服务小区的信号强度（不要权限）和小区身份（要精确位置）。见 `CellularSource`。 */
    CELLULAR(
        Category.WIRELESS, Hardware.TELEPHONY, R.string.source_cellular,
        R.string.unit_dbm, 0, R.string.source_cellular_reference, false,
        shortTitle = R.string.source_cellular_short,
    ),

    /** Wi-Fi：当前连接的 RSSI 和参数，不要权限。见 `WifiSource`。 */
    WIFI(
        Category.WIRELESS, Hardware.WIFI, R.string.source_wifi,
        R.string.unit_dbm, 0, R.string.source_wifi_reference, false,
    ),
    /** 蓝牙：附近 BLE 设备的广播扫描。 */
    BLUETOOTH(
        Category.WIRELESS, Hardware.BLUETOOTH_LE, R.string.source_bluetooth,
        R.string.unit_devices, 0, R.string.source_bluetooth_reference, false,
    ),

    /**
     * 电池：电流（轮询）和电池广播里的电压、温度、电量等（`core/source/battery`）。
     * 不在首页列表里，从设备本体分类页「背后的数据源」进入。
     */
    BATTERY(
        Category.DEVICE, Hardware.BATTERY, R.string.source_battery,
        R.string.unit_milliamp, 0, R.string.source_battery_reference, false,
    ),

    /**
     * 厂商私有传感器这一组（不是单个传感器）。首页一行显示本机有几个（单位「个」），点开是组的列表页，
     * 组里每个传感器用 [SourceKey.Sensor] 打开；列表见 `HardwareInventory.vendorSensors`。
     * 本机一个都没有时 [Hardware.VENDOR_SENSORS] 不存在，这一行不出现。
     */
    VENDOR_SENSORS(
        Category.DEVICE, Hardware.VENDOR_SENSORS, R.string.source_vendor_sensors,
        R.string.unit_sensors, 0, R.string.source_vendor_sensors_reference, false,
        shortTitle = R.string.source_vendor_sensors_short,
    ),
    ;

    val key: SourceKey get() = SourceKey.Builtin(this)

    companion object {
        /** 数据层列表的顺序（v0.0.1 首页「数据源」一栏）：只含有详情页的。是否出现还要看本机硬件。 */
        val dataLayer: List<DataSourceId> = entries.filter { it.hasDetailPage }

        /**
         * 新稿首页「数据源」页签的行，按新稿顺序。是否出现还要看本机硬件（见 `HardwareInventory.homeSources`）；
         * [pending] 的行显示名称和「待做」，不显示读数。
         * 线性加速度、重力、旋转向量、接近不在这张表里，从分类页「背后的数据源」和全传感器列表进入。
         */
        val homeList: List<DataSourceId> = listOf(
            ACCELEROMETER, GYROSCOPE, MAGNETIC_FIELD, LIGHT, PRESSURE, MICROPHONE,
            GNSS_MEASUREMENTS, CELLULAR, WIFI, VENDOR_SENSORS,
        )
    }
}
