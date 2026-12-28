package dev.toolbox.core.catalog

import android.hardware.Sensor
import androidx.annotation.StringRes
import dev.toolbox.R

/** 首页、列表里的「主读数」怎么从原始数组里取。 */
enum class PrimaryValue {
    /** 前三个分量的合成值（三轴传感器）。 */
    MAGNITUDE,

    /** 第一个分量（单值传感器）。 */
    FIRST,

    /** 第二个分量是相关色温，第一个是同一时刻的照度；太暗或没测出来时没有读数，见 [CctValues]。 */
    CCT,

    /** 激光测距的距离；读数不可信时没有，见 [TofValues]。 */
    TOF,

    /** 没有有意义的单个数（姿态四元数、事件型、含义不明的）：只显示原始数组。 */
    NONE,
}

/**
 * 读数要权限才能拿到的传感器。数据源层不申请权限：传感器照样列出，订阅时没有授权就报告「需要权限」，不注册。
 * 「身体活动」由计步页和计步器、步伐检测的数据源页用权限闸门申请，拿到后再订阅；身体传感器（心率）这一版不申请。
 *
 * @property manifestPermissions 任一被授予即可。心率在 targetSdk 36 起改用健康权限，所以两个都写。
 */
enum class SensorPermission(@StringRes val label: Int, val manifestPermissions: List<String>) {
    /** 计步、步伐检测（Android 10 起）。 */
    ACTIVITY_RECOGNITION(
        R.string.permission_activity_recognition,
        listOf("android.permission.ACTIVITY_RECOGNITION"),
    ),

    /** 心率、心跳。 */
    BODY_SENSORS(
        R.string.permission_body_sensors,
        listOf("android.permission.BODY_SENSORS", "android.permission.health.READ_HEART_RATE"),
    ),
}

/**
 * 一种标准传感器类型（`Sensor.TYPE_*`）的说明。只写有公开文档、能确定的内容；
 * 拿不准的分量不给含义（[axes] 比实际数组短），界面对多出来的分量只显示 `values[i]`。
 *
 * @property type 类型编号。
 * @property title 中文名。
 * @property unit 各分量共用的单位；分量单位不同（如头部追踪）或无单位时为 null。
 * @property axes 前几个分量的含义（字符串资源）；空表示不解释，只显示原始数组。
 * @property primary 主读数怎么取。
 * @property category 圆点、主读数区用哪个分类的颜色。
 * @property composite 系统用其他传感器算出来的（融合传感器），而不是一颗独立的芯片。
 * @property basedOn 融合传感器的来源类型（AOSP 文档给出的），非融合为空。
 * @property permission 读数需要的权限；不需要为 null。
 * @property dataSource 对应的 [DataSourceId]（只有默认实例用它）；没有为 null。
 * @property reference 说明卡里的一句参照；null 时用通用的那句（含义来自 Android 文档）。
 * @property tools 没有 [dataSource] 的传感器被哪些工具用到。
 */
data class SensorTypeInfo(
    val type: Int,
    @StringRes val title: Int,
    @StringRes val unit: Int?,
    val axes: List<Int>,
    val primary: PrimaryValue,
    val category: Category,
    val composite: Boolean = false,
    val basedOn: List<Int> = emptyList(),
    val permission: SensorPermission? = null,
    val dataSource: DataSourceId? = null,
    @StringRes val reference: Int? = null,
    val tools: List<ToolId> = emptyList(),
)

/** 后置色温传感器（[SensorTypes.BACK_CCT]）的数组怎么读。纯函数，单元测试覆盖。 */
object CctValues {
    const val LUX = 0
    const val KELVIN = 1

    /** 照度低于它时色温来回乱跳：按实测，8 lx 以下相邻两条读数常差上百 mired。 */
    const val DARK_LUX = 8f

    // 传感器给的数在这个范围以外不是色温，是「没测出来」（给的是几十万、几十亿）
    const val MIN_K = 1_000f
    const val MAX_K = 25_000f

    /** 能拿来显示的色温；数组太短、太暗、没测出来时为 null。 */
    fun kelvin(values: List<Float>): Float? =
        values.getOrNull(KELVIN)?.takeIf { it in MIN_K..MAX_K && values[LUX] >= DARK_LUX }
}

/**
 * 全部标准传感器类型的说明表，另加几种实测核对过含义的厂商私有类型。其余的厂商私有类型
 * （≥ [VENDOR_TYPE_BASE]）和这张表里没有的编号返回 null，只显示系统给的字符串类型、名称和原始数组。
 */
object SensorTypes {

    /** `Sensor.TYPE_DEVICE_PRIVATE_BASE`。≥ 它的是厂商私有类型。 */
    const val VENDOR_TYPE_BASE = Sensor.TYPE_DEVICE_PRIVATE_BASE

    // API 30 以后才有的常量直接写编号（minSdk 29 时用 Sensor.TYPE_* 会有 InlinedApi 提示），
    // 隐藏常量（22–27）也写编号，注释里是 AOSP 的名字
    const val TYPE_TILT_DETECTOR = 22
    const val TYPE_WAKE_GESTURE = 23
    const val TYPE_GLANCE_GESTURE = 24
    const val TYPE_PICK_UP_GESTURE = 25
    const val TYPE_WRIST_TILT_GESTURE = 26
    const val TYPE_DEVICE_ORIENTATION = 27
    const val TYPE_DYNAMIC_SENSOR_META = 32 // 系统 API
    const val TYPE_HINGE_ANGLE = 36 // API 30
    const val TYPE_HEAD_TRACKER = 37 // API 33
    const val TYPE_ACCELEROMETER_LIMITED_AXES = 38 // API 33
    const val TYPE_GYROSCOPE_LIMITED_AXES = 39 // API 33
    const val TYPE_ACCELEROMETER_LIMITED_AXES_UNCALIBRATED = 40 // API 33
    const val TYPE_GYROSCOPE_LIMITED_AXES_UNCALIBRATED = 41 // API 33
    const val TYPE_HEADING = 42 // API 33

    /** 机身背面的环境光传感器：第一个数是照度，其余是 0。 */
    const val BACK_LIGHT = "xiaomi.sensor.back_lux"

    /**
     * 机身背面的色温传感器：照度、相关色温，后面是各颜色通道的原始值。只认连续上报的这一种：
     * 同一颗传感器「变了才报」的那种，前两个数的先后在不同机型上不一样。
     */
    const val BACK_CCT = "xiaomi.sensor.back_cct_strm"

    /** 机身背面的激光测距传感器，数组的含义见 [TofValues]。 */
    const val TOF = "xiaomi.sensor.tof"

    private val XYZ = listOf(R.string.axis_x, R.string.axis_y, R.string.axis_z)
    private val QUATERNION = listOf(R.string.axis_qx, R.string.axis_qy, R.string.axis_qz, R.string.axis_qw)
    private val BIAS = listOf(R.string.axis_x_bias, R.string.axis_y_bias, R.string.axis_z_bias)
    private val DRIFT = listOf(R.string.axis_x_drift, R.string.axis_y_drift, R.string.axis_z_drift)
    private val SUPPORTED = listOf(R.string.axis_x_supported, R.string.axis_y_supported, R.string.axis_z_supported)
    private val EVENT = listOf(R.string.axis_event)

    private const val ACC = Sensor.TYPE_ACCELEROMETER
    private const val GYRO = Sensor.TYPE_GYROSCOPE
    private const val MAG = Sensor.TYPE_MAGNETIC_FIELD

    private val list: List<SensorTypeInfo> = listOf(
        // ── 已有详情页的九种（单位、轴数、参照在 DataSourceId 上，这里保持一致） ──
        SensorTypeInfo(
            ACC, R.string.source_accelerometer, R.string.unit_m_s2, XYZ, PrimaryValue.MAGNITUDE, Category.MOTION,
            dataSource = DataSourceId.ACCELEROMETER,
        ),
        SensorTypeInfo(
            MAG, R.string.source_magnetic_field, R.string.unit_micro_tesla, XYZ, PrimaryValue.MAGNITUDE,
            Category.POSITION, dataSource = DataSourceId.MAGNETIC_FIELD,
        ),
        SensorTypeInfo(
            GYRO, R.string.source_gyroscope, R.string.unit_rad_s, XYZ, PrimaryValue.MAGNITUDE, Category.MOTION,
            dataSource = DataSourceId.GYROSCOPE,
        ),
        SensorTypeInfo(
            Sensor.TYPE_LIGHT, R.string.source_light, R.string.unit_lux, listOf(R.string.axis_illuminance),
            PrimaryValue.FIRST, Category.LIGHT_COLOR, dataSource = DataSourceId.LIGHT,
        ),
        SensorTypeInfo(
            Sensor.TYPE_PRESSURE, R.string.source_pressure, R.string.unit_hpa, listOf(R.string.axis_pressure),
            PrimaryValue.FIRST, Category.POSITION, dataSource = DataSourceId.PRESSURE,
        ),
        SensorTypeInfo(
            Sensor.TYPE_PROXIMITY, R.string.source_proximity, R.string.unit_cm, listOf(R.string.axis_distance),
            PrimaryValue.FIRST, Category.DEVICE, dataSource = DataSourceId.PROXIMITY,
        ),
        SensorTypeInfo(
            Sensor.TYPE_GRAVITY, R.string.source_gravity, R.string.unit_m_s2, XYZ, PrimaryValue.MAGNITUDE,
            Category.MOTION, composite = true, basedOn = listOf(ACC, GYRO), dataSource = DataSourceId.GRAVITY,
        ),
        SensorTypeInfo(
            Sensor.TYPE_LINEAR_ACCELERATION, R.string.source_linear_acceleration, R.string.unit_m_s2, XYZ,
            PrimaryValue.MAGNITUDE, Category.MOTION, composite = true, basedOn = listOf(ACC, GYRO),
            dataSource = DataSourceId.LINEAR_ACCELERATION,
        ),
        SensorTypeInfo(
            Sensor.TYPE_ROTATION_VECTOR, R.string.source_rotation_vector, null,
            QUATERNION + R.string.axis_heading_accuracy_rad, PrimaryValue.NONE, Category.MOTION,
            composite = true, basedOn = listOf(ACC, MAG, GYRO), dataSource = DataSourceId.ROTATION_VECTOR,
        ),
        SensorTypeInfo(
            Sensor.TYPE_STEP_COUNTER, R.string.source_step_counter, R.string.unit_steps,
            listOf(R.string.axis_steps_since_boot), PrimaryValue.FIRST, Category.MOTION,
            composite = true, basedOn = listOf(ACC), permission = SensorPermission.ACTIVITY_RECOGNITION,
            dataSource = DataSourceId.STEP_COUNTER,
        ),

        // ── 其余标准类型 ──
        SensorTypeInfo(
            Sensor.TYPE_ACCELEROMETER_UNCALIBRATED, R.string.sensor_type_accelerometer_uncalibrated,
            R.string.unit_m_s2, XYZ + BIAS, PrimaryValue.MAGNITUDE, Category.MOTION,
        ),
        SensorTypeInfo(
            Sensor.TYPE_GYROSCOPE_UNCALIBRATED, R.string.sensor_type_gyroscope_uncalibrated,
            R.string.unit_rad_s, XYZ + DRIFT, PrimaryValue.MAGNITUDE, Category.MOTION,
        ),
        SensorTypeInfo(
            Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED, R.string.sensor_type_magnetic_field_uncalibrated,
            R.string.unit_micro_tesla, XYZ + BIAS, PrimaryValue.MAGNITUDE, Category.POSITION,
        ),
        SensorTypeInfo(
            Sensor.TYPE_GAME_ROTATION_VECTOR, R.string.sensor_type_game_rotation_vector, null, QUATERNION,
            PrimaryValue.NONE, Category.MOTION, composite = true, basedOn = listOf(ACC, GYRO),
        ),
        SensorTypeInfo(
            Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR, R.string.sensor_type_geomagnetic_rotation_vector, null,
            QUATERNION + R.string.axis_heading_accuracy_rad, PrimaryValue.NONE, Category.POSITION,
            composite = true, basedOn = listOf(ACC, MAG),
        ),
        SensorTypeInfo(
            Sensor.TYPE_STEP_DETECTOR, R.string.sensor_type_step_detector, null, listOf(R.string.axis_step_event),
            PrimaryValue.NONE, Category.MOTION, composite = true, basedOn = listOf(ACC),
            permission = SensorPermission.ACTIVITY_RECOGNITION,
        ),
        SensorTypeInfo(
            Sensor.TYPE_SIGNIFICANT_MOTION, R.string.sensor_type_significant_motion, null, EVENT,
            PrimaryValue.NONE, Category.MOTION, composite = true, basedOn = listOf(ACC),
        ),
        @Suppress("DEPRECATION")
        SensorTypeInfo(
            Sensor.TYPE_AMBIENT_TEMPERATURE, R.string.sensor_type_ambient_temperature, R.string.unit_celsius,
            listOf(R.string.axis_temperature), PrimaryValue.FIRST, Category.DEVICE,
        ),
        @Suppress("DEPRECATION")
        SensorTypeInfo(
            Sensor.TYPE_TEMPERATURE, R.string.sensor_type_temperature, R.string.unit_celsius,
            listOf(R.string.axis_temperature), PrimaryValue.FIRST, Category.DEVICE,
        ),
        SensorTypeInfo(
            Sensor.TYPE_RELATIVE_HUMIDITY, R.string.sensor_type_relative_humidity, R.string.unit_percent,
            listOf(R.string.axis_relative_humidity), PrimaryValue.FIRST, Category.DEVICE,
        ),
        @Suppress("DEPRECATION")
        SensorTypeInfo(
            Sensor.TYPE_ORIENTATION, R.string.sensor_type_orientation, R.string.unit_degree,
            listOf(R.string.axis_azimuth, R.string.axis_pitch, R.string.axis_roll), PrimaryValue.NONE,
            Category.POSITION, composite = true, basedOn = listOf(ACC, MAG),
        ),
        SensorTypeInfo(
            Sensor.TYPE_HEART_RATE, R.string.sensor_type_heart_rate, R.string.unit_bpm,
            listOf(R.string.axis_heart_rate), PrimaryValue.FIRST, Category.DEVICE,
            permission = SensorPermission.BODY_SENSORS,
        ),
        SensorTypeInfo(
            Sensor.TYPE_HEART_BEAT, R.string.sensor_type_heart_beat, null, listOf(R.string.axis_confidence),
            PrimaryValue.NONE, Category.DEVICE, permission = SensorPermission.BODY_SENSORS,
        ),
        SensorTypeInfo(
            Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, R.string.sensor_type_low_latency_offbody_detect, null,
            listOf(R.string.axis_on_body), PrimaryValue.NONE, Category.DEVICE,
        ),
        SensorTypeInfo(
            Sensor.TYPE_POSE_6DOF, R.string.sensor_type_pose_6dof, null,
            listOf(
                R.string.axis_pose_qx, R.string.axis_pose_qy, R.string.axis_pose_qz, R.string.axis_pose_qw,
                R.string.axis_pose_tx, R.string.axis_pose_ty, R.string.axis_pose_tz,
                R.string.axis_pose_dqx, R.string.axis_pose_dqy, R.string.axis_pose_dqz, R.string.axis_pose_dqw,
                R.string.axis_pose_dtx, R.string.axis_pose_dty, R.string.axis_pose_dtz,
                R.string.axis_pose_sequence,
            ),
            PrimaryValue.NONE, Category.MOTION, composite = true,
        ),
        SensorTypeInfo(
            Sensor.TYPE_STATIONARY_DETECT, R.string.sensor_type_stationary_detect, null, EVENT,
            PrimaryValue.NONE, Category.MOTION, composite = true, basedOn = listOf(ACC),
        ),
        SensorTypeInfo(
            Sensor.TYPE_MOTION_DETECT, R.string.sensor_type_motion_detect, null, EVENT,
            PrimaryValue.NONE, Category.MOTION, composite = true, basedOn = listOf(ACC),
        ),
        SensorTypeInfo(
            TYPE_DYNAMIC_SENSOR_META, R.string.sensor_type_dynamic_sensor_meta, null, emptyList(),
            PrimaryValue.NONE, Category.DEVICE,
        ),
        // 折叠屏的铰链角度量的是手机自己，和距离感应一样算设备本体
        SensorTypeInfo(
            TYPE_HINGE_ANGLE, R.string.sensor_type_hinge_angle, R.string.unit_degree,
            listOf(R.string.axis_hinge_angle), PrimaryValue.FIRST, Category.DEVICE,
        ),
        SensorTypeInfo(
            TYPE_HEAD_TRACKER, R.string.sensor_type_head_tracker, null,
            listOf(
                R.string.axis_head_rx, R.string.axis_head_ry, R.string.axis_head_rz,
                R.string.axis_head_vx, R.string.axis_head_vy, R.string.axis_head_vz,
                R.string.axis_head_discontinuity,
            ),
            PrimaryValue.NONE, Category.MOTION,
        ),
        SensorTypeInfo(
            TYPE_ACCELEROMETER_LIMITED_AXES, R.string.sensor_type_accelerometer_limited_axes,
            R.string.unit_m_s2, XYZ + SUPPORTED, PrimaryValue.NONE, Category.MOTION,
        ),
        SensorTypeInfo(
            TYPE_GYROSCOPE_LIMITED_AXES, R.string.sensor_type_gyroscope_limited_axes,
            R.string.unit_rad_s, XYZ + SUPPORTED, PrimaryValue.NONE, Category.MOTION,
        ),
        SensorTypeInfo(
            TYPE_ACCELEROMETER_LIMITED_AXES_UNCALIBRATED,
            R.string.sensor_type_accelerometer_limited_axes_uncalibrated,
            R.string.unit_m_s2, XYZ + BIAS + SUPPORTED, PrimaryValue.NONE, Category.MOTION,
        ),
        SensorTypeInfo(
            TYPE_GYROSCOPE_LIMITED_AXES_UNCALIBRATED, R.string.sensor_type_gyroscope_limited_axes_uncalibrated,
            R.string.unit_rad_s, XYZ + DRIFT + SUPPORTED, PrimaryValue.NONE, Category.MOTION,
        ),
        SensorTypeInfo(
            TYPE_HEADING, R.string.sensor_type_heading, R.string.unit_degree,
            listOf(R.string.axis_heading, R.string.axis_heading_accuracy), PrimaryValue.FIRST, Category.POSITION,
        ),

        // ── 隐藏类型：只有名字，分量含义 AOSP 只写了「触发时为 1」或编号，按事件处理 ──
        SensorTypeInfo(
            TYPE_TILT_DETECTOR, R.string.sensor_type_tilt_detector, null, EVENT, PrimaryValue.NONE,
            Category.MOTION, composite = true, basedOn = listOf(ACC),
        ),
        SensorTypeInfo(
            TYPE_WAKE_GESTURE, R.string.sensor_type_wake_gesture, null, EVENT, PrimaryValue.NONE,
            Category.DEVICE, composite = true,
        ),
        SensorTypeInfo(
            TYPE_GLANCE_GESTURE, R.string.sensor_type_glance_gesture, null, EVENT, PrimaryValue.NONE,
            Category.DEVICE, composite = true,
        ),
        SensorTypeInfo(
            TYPE_PICK_UP_GESTURE, R.string.sensor_type_pick_up_gesture, null, EVENT, PrimaryValue.NONE,
            Category.DEVICE, composite = true,
        ),
        SensorTypeInfo(
            TYPE_WRIST_TILT_GESTURE, R.string.sensor_type_wrist_tilt_gesture, null, EVENT, PrimaryValue.NONE,
            Category.DEVICE, composite = true,
        ),
        SensorTypeInfo(
            TYPE_DEVICE_ORIENTATION, R.string.sensor_type_device_orientation, null,
            listOf(R.string.axis_device_orientation), PrimaryValue.NONE, Category.DEVICE, composite = true,
            basedOn = listOf(ACC),
        ),
    )

    private val byType: Map<Int, SensorTypeInfo> = list.associateBy { it.type }

    /**
     * 认得的厂商私有类型。编号由厂商自己定，不同机型可能撞号，所以按完整的字符串类型认，不看机型；
     * [SensorTypeInfo.type] 只写起始编号。
     */
    private val vendorTypes: Map<String, SensorTypeInfo> = mapOf(
        BACK_LIGHT to SensorTypeInfo(
            VENDOR_TYPE_BASE, R.string.source_back_light, R.string.unit_lux, listOf(R.string.axis_illuminance),
            PrimaryValue.FIRST, Category.LIGHT_COLOR,
            reference = R.string.source_back_light_reference, tools = listOf(ToolId.LIGHT_METER),
        ),
        BACK_CCT to SensorTypeInfo(
            VENDOR_TYPE_BASE, R.string.source_back_cct, null, listOf(R.string.axis_illuminance, R.string.axis_cct),
            PrimaryValue.CCT, Category.LIGHT_COLOR,
            reference = R.string.source_back_cct_reference, tools = listOf(ToolId.COLOR_TEMPERATURE),
        ),
        TOF to SensorTypeInfo(
            VENDOR_TYPE_BASE, R.string.source_tof, R.string.unit_mm, listOf(R.string.axis_distance),
            PrimaryValue.TOF, Category.LIGHT_COLOR,
            reference = R.string.source_tof_reference, tools = listOf(ToolId.LASER_DISTANCE),
        ),
    )

    /** 全部已知类型，按上面的顺序。 */
    val all: List<SensorTypeInfo> get() = list

    /** 标准类型的说明；厂商私有和不认识的编号返回 null。 */
    operator fun get(type: Int): SensorTypeInfo? = byType[type]

    /** 一个传感器的说明：标准类型按编号，厂商私有的按字符串类型；不认识的返回 null。 */
    fun of(type: Int, stringType: String): SensorTypeInfo? = if (isVendorType(type)) vendorTypes[stringType] else byType[type]

    fun isVendorType(type: Int): Boolean = type >= VENDOR_TYPE_BASE

    /** [DataSourceId] 对应的传感器类型编号；不是传感器的数据源返回 null。 */
    fun typeOf(id: DataSourceId): Int? = list.firstOrNull { it.dataSource == id }?.type
}
