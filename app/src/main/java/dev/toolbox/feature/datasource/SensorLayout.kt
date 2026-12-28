package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.CctValues
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.PrimaryValue
import dev.toolbox.core.catalog.SensorTypeInfo
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.TofValues
import dev.toolbox.ui.components.ChartRange
import kotlin.math.sqrt

/** 页面属于哪一套版式。 */
enum class LayoutFamily {
    /** 常用的九种传感器（默认实例）：精度、纵轴各自定好。 */
    KNOWN,

    /** 其余标准类型（和已知类型的第二个实例）：按 [SensorTypes] 里的含义、单位排。 */
    GENERIC,

    /** 厂商私有：系统名称做标题，原始数组一个分量一行。 */
    VENDOR,

    /** 不在类型表里的标准编号：和厂商私有一样只列原始数组，说明换一句。 */
    UNKNOWN_TYPE,
}

/** 主读数区显示什么。 */
enum class PanelKind {
    /** 前三个分量的合成值，下面列 X / Y / Z。 */
    MAGNITUDE,

    /** 单位四元数的标量分量 w，下面列 x / y / z。 */
    QUATERNION_W,

    /** 第一个分量。 */
    SCALAR,

    /** 色温（[CctValues]），图表也只画它；同一条读数里的照度列在资料卡里。 */
    CCT,

    /** 激光测距的距离（[TofValues]），图表也只画它。 */
    TOF,

    /** 没有能代表整个读数的单个数：不显示主读数区，一个分量一行。 */
    NONE,
}

/** 图表画什么。 */
enum class ChartKind {
    /** 前 n 个分量画在一张图里（n = [SensorLayout.chartAxes]）；只有一个时是一条粗线。 */
    AXES,

    /** x、y、z 三条细线加 w 粗线。 */
    QUATERNION,

    /** 各分量含义、大小都不一样，不能共用一根纵轴：一个分量一行，各画各的。 */
    LANES,
}

/** 硬件信息里「量程」的写法。 */
enum class RangeStyle {
    /** 「±78.5」：各轴可正可负的矢量。 */
    SYMMETRIC,

    /** 「0–5」：只会是正数的量（光照、气压、距离、湿度、步数）。 */
    FROM_ZERO,

    /** 只写数字：不知道含义时不加修饰。 */
    PLAIN,
}

/**
 * 一个传感器页面的版式。纯数据，由 [SensorLayouts.of] 按键和类型算出，单元测试覆盖。
 *
 * @property number 主读数和右边各分量的小数位。
 * @property axisLabels 主读数区下面几张小卡的分量名（最多 3 个，顺序同 values）。
 * @property chartAxes 曲线历史保存几个分量；[ChartKind.LANES] 时按实际数组长度，这里是 0。
 * @property axis 纵轴的范围。
 * @property extrasFrom 从第几个分量开始列在资料卡里（未校准的偏差估计这类图上不画的）；[NO_EXTRAS] 表示没有。
 * @property cellMeanings 各分量的含义（下标同 values），比数组短时多出来的只写 `values[i]`。
 * @property note 说明卡里「参照」的文字；厂商私有和不认识的类型另有说法，这里为 null。
 * @property proximityMaxRange 接近传感器的量程，说明卡里写「5 表示远」。
 */
data class SensorLayout(
    val family: LayoutFamily,
    val known: DataSourceId?,
    val panel: PanelKind,
    @StringRes val unit: Int?,
    val number: NumberStyle,
    val axisLabels: List<Int>,
    val chart: ChartKind,
    val chartAxes: Int,
    val axis: ChartRange,
    val extrasFrom: Int,
    val cellMeanings: List<Int>,
    @StringRes val note: Int?,
    val rangeStyle: RangeStyle,
    val showTools: Boolean,
    val calibrationLabel: Boolean = false,
    val proximityMaxRange: Float? = null,
) {
    companion object {
        const val NO_EXTRAS = Int.MAX_VALUE
    }
}

/** 主读数区的数值：合成值、w 或第一个分量。数组不够长或含非有限值时为 null。纯函数。 */
fun panelValue(layout: SensorLayout, values: List<Float>): Float? = when (layout.panel) {
    PanelKind.MAGNITUDE -> magnitude(values)
    PanelKind.QUATERNION_W -> quaternionW(values)
    PanelKind.SCALAR -> values.firstOrNull()?.takeIf { it.isFinite() }
    PanelKind.CCT -> CctValues.kelvin(values)
    PanelKind.TOF -> TofValues.distanceMm(values.toFloatArray())
    PanelKind.NONE -> null
}

/** 前三个分量的合成值（不足三个时用有的那几个）。 */
fun magnitude(values: List<Float>): Float? {
    if (values.isEmpty()) return null
    var sum = 0.0
    for (i in 0 until minOf(3, values.size)) {
        val v = values[i]
        if (!v.isFinite()) return null
        sum += v.toDouble() * v
    }
    return sqrt(sum).toFloat()
}

/**
 * 单位四元数的 w。有第四个分量时直接用；早期设备只报 x、y、z 三个，按「平方和为 1」补出来（w ≥ 0）。
 */
fun quaternionW(values: List<Float>): Float? {
    if (values.size >= 4) return values[3].takeIf { it.isFinite() }
    if (values.size < 3 || values.take(3).any { !it.isFinite() }) return null
    val s = values[0] * values[0] + values[1] * values[1] + values[2] * values[2]
    return sqrt((1f - s).coerceAtLeast(0f))
}

/** 曲线历史用的读数：四元数版式只有 x、y、z 时补上 w；色温、激光测距只留主读数，没测出来的断开；其余原样。 */
fun historyValues(layout: SensorLayout, values: FloatArray): FloatArray {
    if (layout.panel == PanelKind.CCT) return floatArrayOf(CctValues.kelvin(values.asList()) ?: Float.NaN)
    if (layout.panel == PanelKind.TOF) return floatArrayOf(TofValues.distanceMm(values) ?: Float.NaN)
    if (layout.chart != ChartKind.QUATERNION || values.size >= 4) return values
    val w = quaternionW(values.toList()) ?: Float.NaN
    return FloatArray(4) { if (it < values.size) values[it] else if (it == 3) w else Float.NaN }
}

object SensorLayouts {

    /** 一个分量一行时最多列几行；厂商私有的数组可能更长，后面的只在录制里有。 */
    const val MAX_LANES = 64

    /** 和 [SensorTypes] 里的写法一致，判断「是不是单位四元数」。 */
    private val QUATERNION_AXES = listOf(R.string.axis_qx, R.string.axis_qy, R.string.axis_qz, R.string.axis_qw)

    private val XYZ = listOf(R.string.axis_x, R.string.axis_y, R.string.axis_z)

    /**
     * 版式。
     *
     * - 定好版式的九种只用于 [SourceKey.Builtin]（默认实例）：同类型的其他实例可能是调试用的、或含义不同的
     *   （AOSP 的「Gyroscope Bias (debug)」也报类型 1），按通用版式更稳妥。
     * - 其余标准类型、认得的厂商私有类型按 [SensorTypeInfo.primary] 和分量含义来；不认识的只列原始数组。
     *
     * @param typeInfo 类型说明（[SensorTypes.of]）；不认识的类型为 null。
     * @param maximumRange 系统报告的量程（接近传感器用）。
     */
    fun of(key: SourceKey, type: Int, typeInfo: SensorTypeInfo?, maximumRange: Float?): SensorLayout {
        val known = key.builtinId?.takeIf { it in KNOWN_IDS }
        if (known != null) return known(known, maximumRange)
        return when {
            typeInfo != null -> generic(typeInfo)
            SensorTypes.isVendorType(type) -> raw(LayoutFamily.VENDOR)
            else -> raw(LayoutFamily.UNKNOWN_TYPE)
        }
    }

    private val KNOWN_IDS = setOf(
        DataSourceId.ACCELEROMETER, DataSourceId.LINEAR_ACCELERATION, DataSourceId.GRAVITY,
        DataSourceId.GYROSCOPE, DataSourceId.ROTATION_VECTOR, DataSourceId.MAGNETIC_FIELD,
        DataSourceId.LIGHT, DataSourceId.PRESSURE, DataSourceId.PROXIMITY,
    )

    private fun threeAxis(id: DataSourceId, decimals: Int, lo: Float, hi: Float) = SensorLayout(
        family = LayoutFamily.KNOWN,
        known = id,
        panel = PanelKind.MAGNITUDE,
        unit = id.unit,
        number = NumberStyle(decimals),
        axisLabels = XYZ,
        chart = ChartKind.AXES,
        chartAxes = 3,
        axis = ChartRange.AtLeast(lo, hi),
        extrasFrom = SensorLayout.NO_EXTRAS,
        cellMeanings = emptyList(),
        note = id.reference,
        rangeStyle = RangeStyle.SYMMETRIC,
        showTools = true,
        calibrationLabel = id == DataSourceId.MAGNETIC_FIELD,
    )

    private fun scalar(id: DataSourceId, number: NumberStyle, axis: ChartRange, proximityMaxRange: Float? = null) = SensorLayout(
        family = LayoutFamily.KNOWN,
        known = id,
        panel = PanelKind.SCALAR,
        unit = id.unit,
        number = number,
        axisLabels = emptyList(),
        chart = ChartKind.AXES,
        chartAxes = 1,
        axis = axis,
        extrasFrom = SensorLayout.NO_EXTRAS,
        cellMeanings = emptyList(),
        note = id.reference,
        rangeStyle = RangeStyle.FROM_ZERO,
        showTools = true,
        proximityMaxRange = proximityMaxRange,
    )

    /**
     * 常用的九种，精度和纵轴各自定好。纵轴平时不动，读数超出时放开：加速度计、重力的一格是 5，
     * 静止时三条线分得开；光线从 0 起，读数上面多留一截。
     */
    private fun known(id: DataSourceId, maximumRange: Float?): SensorLayout = when (id) {
        DataSourceId.ACCELEROMETER, DataSourceId.GRAVITY -> threeAxis(id, 2, -5f, 15f)
        DataSourceId.LINEAR_ACCELERATION -> threeAxis(id, 2, -3f, 3f)
        DataSourceId.GYROSCOPE -> threeAxis(id, 3, -1f, 1f)
        DataSourceId.MAGNETIC_FIELD -> threeAxis(id, 1, -60f, 60f)
        DataSourceId.ROTATION_VECTOR -> SensorLayout(
            family = LayoutFamily.KNOWN,
            known = id,
            panel = PanelKind.QUATERNION_W,
            unit = null,
            number = NumberStyle(3),
            axisLabels = QUATERNION_AXES.take(3),
            chart = ChartKind.QUATERNION,
            chartAxes = 4,
            axis = UNIT_RANGE,
            extrasFrom = SensorLayout.NO_EXTRAS,
            cellMeanings = emptyList(),
            note = id.reference,
            rangeStyle = RangeStyle.SYMMETRIC,
            showTools = true,
        )
        DataSourceId.LIGHT -> scalar(id, NumberStyle(0, extraDecimalBelowTen = true), LUX_RANGE)
        DataSourceId.PRESSURE -> scalar(id, NumberStyle(2), ChartRange.Auto(minSpan = 1.5f))
        DataSourceId.PROXIMITY -> {
            val max = maximumRange?.takeIf { it.isFinite() && it > 0f }
            scalar(
                id, NumberStyle(null),
                axis = if (max != null) ChartRange.AtLeast(0f, max) else ChartRange.Auto(minSpanFor(R.string.unit_cm)),
                proximityMaxRange = max,
            )
        }
        else -> error("不是九种之一：$id")
    }

    /** 照度从 0 起，读数上面多留一截。 */
    private val LUX_RANGE = ChartRange.AtLeast(0f, 100f, padding = 0.2f)

    /** 单位四元数的分量都在 −1 到 1。 */
    private val UNIT_RANGE = ChartRange.AtLeast(-1f, 1f)

    /** 按单位定主读数的小数位；没有单位（含义不明）时自动。 */
    internal fun numberFor(@StringRes unit: Int?): NumberStyle = when (unit) {
        R.string.unit_m_s2, R.string.unit_hpa -> NumberStyle(2)
        R.string.unit_rad_s -> NumberStyle(3)
        R.string.unit_micro_tesla, R.string.unit_celsius, R.string.unit_percent, R.string.unit_degree ->
            NumberStyle(1)
        R.string.unit_lux -> NumberStyle(0, extraDecimalBelowTen = true)
        R.string.unit_steps, R.string.unit_bpm, R.string.unit_kelvin, R.string.unit_mm -> NumberStyle(0)
        else -> NumberStyle(null)
    }

    /**
     * 自动纵轴的最小宽度，按单位给，大约是这类传感器静止时噪声的几十倍（陀螺仪噪声约 0.001 rad/s，
     * 纵轴至少 0.2 rad/s 宽）。不知道单位时为 0。
     */
    internal fun minSpanFor(@StringRes unit: Int?): Float = when (unit) {
        R.string.unit_m_s2 -> 1f
        R.string.unit_rad_s -> 0.2f
        R.string.unit_micro_tesla, R.string.unit_degree, R.string.unit_percent, R.string.unit_steps,
        R.string.unit_bpm -> 10f
        R.string.unit_celsius, R.string.unit_hpa, R.string.unit_cm -> 2f
        R.string.unit_lux -> 50f
        R.string.unit_kelvin -> 500f
        R.string.unit_mm -> 100f
        else -> 0f
    }

    private val NON_NEGATIVE_UNITS = setOf(
        R.string.unit_percent, R.string.unit_steps, R.string.unit_lux, R.string.unit_hpa, R.string.unit_cm,
        R.string.unit_bpm,
    )

    private fun generic(info: SensorTypeInfo): SensorLayout {
        val base = SensorLayout(
            family = LayoutFamily.GENERIC,
            known = null,
            panel = PanelKind.NONE,
            unit = info.unit,
            number = numberFor(info.unit),
            axisLabels = emptyList(),
            chart = ChartKind.LANES,
            chartAxes = 0,
            axis = ChartRange.Auto(minSpanFor(info.unit)),
            extrasFrom = SensorLayout.NO_EXTRAS,
            cellMeanings = info.axes,
            note = info.reference ?: R.string.datasource_generic_reference,
            rangeStyle = RangeStyle.PLAIN,
            showTools = true,
        )
        val axes = info.axes
        return when {
            // 单位四元数：游戏旋转向量、地磁旋转向量、旋转向量的其他实例
            axes.size >= 4 && axes.take(4) == QUATERNION_AXES -> base.copy(
                panel = PanelKind.QUATERNION_W,
                unit = null,
                number = NumberStyle(3),
                axisLabels = QUATERNION_AXES.take(3),
                chart = ChartKind.QUATERNION,
                chartAxes = 4,
                axis = UNIT_RANGE,
                extrasFrom = 4,
                rangeStyle = RangeStyle.SYMMETRIC,
            )
            // 三轴（未校准的加速度计、陀螺仪、磁力计）：后面的偏差估计列在资料卡里
            info.primary == PrimaryValue.MAGNITUDE -> base.copy(
                panel = PanelKind.MAGNITUDE,
                axisLabels = axes.take(3).ifEmpty { XYZ },
                chart = ChartKind.AXES,
                chartAxes = 3,
                axis = when (info.unit) {
                    R.string.unit_m_s2 -> ChartRange.AtLeast(-5f, 15f)
                    R.string.unit_rad_s -> ChartRange.AtLeast(-1f, 1f)
                    R.string.unit_micro_tesla -> ChartRange.AtLeast(-60f, 60f)
                    else -> base.axis
                },
                extrasFrom = 3,
                rangeStyle = RangeStyle.SYMMETRIC,
            )
            info.primary == PrimaryValue.CCT -> base.copy(
                panel = PanelKind.CCT,
                unit = R.string.unit_kelvin,
                number = numberFor(R.string.unit_kelvin),
                chart = ChartKind.AXES,
                chartAxes = 1,
                axis = ChartRange.Auto(minSpanFor(R.string.unit_kelvin)),
            )
            info.primary == PrimaryValue.TOF -> base.copy(
                panel = PanelKind.TOF,
                chart = ChartKind.AXES,
                chartAxes = 1,
                rangeStyle = RangeStyle.FROM_ZERO,
            )
            // 单值（温度、湿度、铰链角度、步数……）：第一个分量做主读数，其余列在资料卡里；
            // 厂商私有的后面几个数不知道是什么，不列（录制里有）
            info.primary == PrimaryValue.FIRST -> base.copy(
                panel = PanelKind.SCALAR,
                chart = ChartKind.AXES,
                chartAxes = 1,
                axis = if (info.unit == R.string.unit_lux) LUX_RANGE else base.axis,
                extrasFrom = if (SensorTypes.isVendorType(info.type)) SensorLayout.NO_EXTRAS else 1,
                rangeStyle = if (info.unit in NON_NEGATIVE_UNITS) RangeStyle.FROM_ZERO else RangeStyle.PLAIN,
            )
            // 没有主读数（方向、各种事件、6 自由度、头部追踪）或含义不明：一个分量一行
            else -> base
        }
    }

    private fun raw(family: LayoutFamily) = SensorLayout(
        family = family,
        known = null,
        panel = PanelKind.NONE,
        unit = null,
        number = NumberStyle(null),
        axisLabels = emptyList(),
        chart = ChartKind.LANES,
        chartAxes = 0,
        axis = ChartRange.Auto(),
        extrasFrom = SensorLayout.NO_EXTRAS,
        cellMeanings = emptyList(),
        note = null,
        rangeStyle = RangeStyle.PLAIN,
        showTools = false,
    )
}
