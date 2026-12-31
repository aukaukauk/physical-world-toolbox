package dev.toolbox.feature.datasource

import dev.toolbox.R
import dev.toolbox.core.catalog.SensorTypeInfo
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.tr
import kotlin.math.sqrt

/**
 * 一个传感器的一行有哪些列（录制和「导出 CSV」用同一套）：
 *
 * 1. 前 [components] 个分量，原样（`values[i]`）。
 * 2. [magnitude] 为 true 时（三轴传感器）：前三个分量的合成值 √(X²+Y²+Z²)，在每条原始读数上算。
 * 3. 系统报告的精度（`SensorEvent.accuracy`，磁力计的校准状态就在这里）。
 * 4. [lengthColumn] 为 true 时（厂商私有、不认识的类型）：这条读数的数组实际有多长。
 */
data class SensorRowSpec(val components: Int, val magnitude: Boolean, val lengthColumn: Boolean) {
    val width: Int get() = components + (if (magnitude) 1 else 0) + 1 + (if (lengthColumn) 1 else 0)
}

/**
 * 传感器数据源页的录制：列、读数到一行的映射。纯逻辑，单元测试覆盖。
 *
 * - 录的是原始读数（每个分量、原始数组的每一项），不是主读数区平滑后的值，也不是曲线为了滚动补出来的点。
 * - 列按开始那一刻的这条读数来定（[spec]）：分量数 = 数组长度。标准类型的数组长度由类型决定，不会变；
 *   厂商私有和不认识的类型要等第一条读数来了才知道，所以没有读数时不能开始录制。
 * - 录制中数组长度变了：多出来的分量不录，少了的格子是空的（NaN）。厂商私有和不认识的类型多录一列
 *   「数组长度」，看得出是哪几行变了。
 */
object SensorRecording {

    /** 最多录多少个分量（和页面能画的行数一样）。超出的不录。 */
    const val MAX_COMPONENTS = SensorLayouts.MAX_LANES

    /** 精度一列的编码，就是 `SensorManager.SENSOR_STATUS_*` 的值，写进列名。 */
    fun accuracyCode(accuracy: SensorAccuracy): Double = when (accuracy) {
        SensorAccuracy.NO_CONTACT -> -1.0
        SensorAccuracy.UNRELIABLE -> 0.0
        SensorAccuracy.LOW -> 1.0
        SensorAccuracy.MEDIUM -> 2.0
        SensorAccuracy.HIGH -> 3.0
    }

    /** 数组长度为 [length] 的读数该有哪些列。 */
    fun spec(layout: SensorLayout, length: Int): SensorRowSpec {
        val n = length.coerceIn(0, MAX_COMPONENTS)
        return SensorRowSpec(
            components = n,
            magnitude = layout.panel == PanelKind.MAGNITUDE && n >= 3,
            lengthColumn = layout.family == LayoutFamily.VENDOR || layout.family == LayoutFamily.UNKNOWN_TYPE,
        )
    }

    /**
     * 把一条读数填进 [out]（长度等于 [SensorRowSpec.width]）。数组比列短时缺的分量是 NaN，长了多的不要；
     * 非有限值是 NaN（数据源层已经丢掉了，这里再挡一次）。
     */
    fun fill(spec: SensorRowSpec, values: FloatArray, accuracy: SensorAccuracy, out: DoubleArray) {
        require(out.size == spec.width) { "列数不对" }
        for (i in 0 until spec.components) {
            out[i] = if (i < values.size) values[i].orNaN() else Double.NaN
        }
        var k = spec.components
        if (spec.magnitude) out[k++] = magnitudeOf(values)
        out[k++] = accuracyCode(accuracy)
        if (spec.lengthColumn) out[k] = values.size.toDouble()
    }

    /** 前三个分量的合成值；不足三个或有非有限值时是 NaN。 */
    private fun magnitudeOf(values: FloatArray): Double {
        if (values.size < 3) return Double.NaN
        var sum = 0.0
        for (i in 0 until 3) {
            val v = values[i]
            if (!v.isFinite()) return Double.NaN
            sum += v.toDouble() * v
        }
        return sqrt(sum)
    }

    /**
     * 各列的标识、名称、单位，顺序同 [fill]。
     *
     * - 名称带上传感器名（页面标题），离开页面也看得懂是哪个传感器：「加速度计 X 轴（设备坐标系）」
     *   「旋转向量 四元数 x 分量」「气压计 气压」。量的名字和传感器名一样时只写一遍（「相对湿度」）。
     *   类型表里没写含义的分量就叫 `values[i]`，不猜。
     * - 单位用类型表里的，照度、色温用它们自己的；没有含义的分量、本身没有单位的分量（「触发时为 1」「1 / 0」）不写单位。
     *
     * @param title 传感器名，和页面标题一样。
     * @param typeInfo 类型说明；厂商私有和不认识的类型为 null。
     * @param text 取字符串资源（分量含义、单位）。
     */
    fun columns(spec: SensorRowSpec, typeInfo: SensorTypeInfo?, title: String, text: (Int) -> String): List<RecordColumn> {
        val unit = typeInfo?.unit?.let(text)
        val used = HashSet<String>()
        val list = ArrayList<RecordColumn>(spec.width)
        for (i in 0 until spec.components) {
            val meaning = typeInfo?.axes?.getOrNull(i)
            val key = (meaning?.let { KEYS[it] } ?: "v$i").takeIf { used.add(it) } ?: "v$i".also { used.add(it) }
            val label = when {
                meaning == null -> "$title values[$i]"
                meaning in DEVICE_AXES -> tr("$title ${text(meaning)} 轴（设备坐标系）", "$title ${text(meaning)} axis (device coordinates)")
                meaning in QUATERNION -> tr("$title 四元数 ${text(meaning)} 分量", "$title quaternion ${text(meaning)}")
                text(meaning) == title -> title
                else -> "$title ${text(meaning)}"
            }
            val own = OWN_UNITS[meaning]?.let(text) ?: unit
            list += RecordColumn(key, label, own.takeIf { meaning != null && meaning !in UNITLESS })
        }
        if (spec.magnitude) {
            list += RecordColumn("magnitude", tr("$title 合成值（前三个分量算出的 √(X²+Y²+Z²)）", "$title magnitude (√(X²+Y²+Z²) of the first three components)"), unit)
        }
        list += RecordColumn("accuracy", tr("$title 系统报告的精度（−1 未接触 / 0 不可信 / 1 低 / 2 中 / 3 高）", "$title accuracy reported by the system (−1 no contact / 0 unreliable / 1 low / 2 medium / 3 high)"), null)
        if (spec.lengthColumn) {
            list += RecordColumn(
                "array_length",
                tr("$title 这条读数的数组长度（开始录制时是 ${spec.components}；变长时多出的分量不录，变短时缺的格子留空）", "$title array length of this reading (${spec.components} at the start of recording; extra components are not recorded, missing ones are left blank)"),
                null,
            )
        }
        return list
    }

    private val DEVICE_AXES = setOf(R.string.axis_x, R.string.axis_y, R.string.axis_z)

    private val QUATERNION = setOf(R.string.axis_qx, R.string.axis_qy, R.string.axis_qz, R.string.axis_qw)

    /** 分量本身没有单位（开关、计数、事件、编号），或者单位已经写在含义里。 */
    private val UNITLESS = setOf(
        R.string.axis_x_supported, R.string.axis_y_supported, R.string.axis_z_supported,
        R.string.axis_event, R.string.axis_step_event, R.string.axis_confidence, R.string.axis_on_body,
        R.string.axis_device_orientation, R.string.axis_pose_sequence, R.string.axis_head_discontinuity,
        R.string.axis_heading_accuracy_rad,
    )

    /** 一条读数里各分量单位不同时，按分量定的单位。 */
    private val OWN_UNITS: Map<Int, Int> = mapOf(
        R.string.axis_illuminance to R.string.unit_lux,
        R.string.axis_cct to R.string.unit_kelvin,
    )

    /** 常见分量的列标识；其余是 `v<下标>`。 */
    private val KEYS: Map<Int, String> = mapOf(
        R.string.axis_x to "x",
        R.string.axis_y to "y",
        R.string.axis_z to "z",
        R.string.axis_qx to "qx",
        R.string.axis_qy to "qy",
        R.string.axis_qz to "qz",
        R.string.axis_qw to "qw",
        R.string.axis_illuminance to "illuminance",
        R.string.axis_cct to "cct",
        R.string.axis_pressure to "pressure",
        R.string.axis_distance to "distance",
        R.string.axis_temperature to "temperature",
        R.string.axis_relative_humidity to "relative_humidity",
        R.string.axis_steps_since_boot to "steps_since_boot",
    )
}
