package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.PrimaryValue
import dev.toolbox.core.catalog.SensorTypeInfo
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import kotlin.math.sqrt

/** 页面属于哪一套版式。 */
enum class LayoutFamily {
    /** v2 稿画了的九种传感器（默认实例）：按稿子的标签、精度、纵轴。 */
    KNOWN,

    /** 其余标准类型（和已知类型的第二个实例）：按 [SensorTypes] 里的含义、单位排。 */
    GENERIC,

    /** 厂商私有：系统名称做标题，原始数组逐格列出（DataVendor 稿）。 */
    VENDOR,

    /** 不在类型表里的标准编号：和厂商私有一样只列原始数组，说明换一句。 */
    UNKNOWN_TYPE,
}

/** 主读数区显示什么。 */
enum class PanelKind {
    /** 前三个分量的合成值，右边列 X / Y / Z。 */
    MAGNITUDE,

    /** 单位四元数的标量分量 w，右边列 x / y / z。 */
    QUATERNION_W,

    /** 第一个分量。 */
    SCALAR,

    /** 没有能代表整个读数的单个数：不显示主读数区，只列各分量。 */
    NONE,
}

/** 曲线画哪几条线。 */
enum class ChartKind {
    /** X、Y、Z 三条细线加合成值粗线。 */
    AXES_WITH_MAGNITUDE,

    /** 前 n 个分量（n = [SensorLayout.chartAxes]）；只有一个时是一条粗线。 */
    AXES,

    /** x、y、z 三条细线加 w 粗线。 */
    QUATERNION,

    /** 点格子选一个通道，只画这一条。历史里保存全部通道，切换时不用重新积累。 */
    CHANNEL,
}

/** 纵轴怎么定。 */
sealed interface AxisPolicy {
    /** 固定（稿子写死的，例如加速度计 −4 到 12）。 */
    data class Fixed(val lo: Float, val hi: Float) : AxisPolicy

    /** 光线：从 0 起，至少到 600 lux，超出时按 1 / 2 / 5 的整数往上放大。 */
    data object Light : AxisPolicy

    /** 气压：围绕当前值，至少 1.5 hPa 宽，两端取 0.5 的整数倍。 */
    data object Pressure : AxisPolicy

    /**
     * 按数据取整到好读的刻度（1 / 2 / 2.5 / 5 × 10ⁿ）。
     *
     * @property minSpan 纵轴至少这么宽（单位已知时按 [SensorLayouts.minSpanFor] 给）：读数几乎不变时画成一条平线，
     *   不把传感器的噪声放大成满屏锯齿。
     */
    data class Nice(val minSpan: Float = 0f) : AxisPolicy

    /**
     * 接近：−1 到量程 + 1（稿子是 −1 到 6，量程 5）。有的手机报的量程比实际「远」值小，
     * 读数超出量程时上端跟着放大，不把线压在图表顶上。
     */
    data class Proximity(val maxRange: Float) : AxisPolicy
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

/** 「参照」下面的刻度条。 */
enum class ScaleKind {
    /** 0–20 m/s²，9.81 附近是正常范围。 */
    ACCELERATION,

    /** 0–120 μT，25–65 是地磁场的正常范围。 */
    MAGNETIC,

    /** 1 到 10 万 lux 的对数刻度，100–1000 是室内照明。 */
    LIGHT,
}

/**
 * 一个传感器页面的版式。纯数据，由 [SensorLayouts.of] 按键和类型算出，单元测试覆盖。
 *
 * @property panelLabel 主读数区的小标签；[PanelKind.NONE] 时为 null。
 * @property number 主读数和右边各分量的小数位。
 * @property axisLabels 主读数区右边的分量名（最多 3 个，顺序同 values）。
 * @property chartAxes 曲线历史保存几个分量；[ChartKind.CHANNEL] 时按实际数组长度，这里是 0。
 * @property thickLegend 图例「粗线是 …」；没有粗线（或只有一条线）时为 null。
 * @property firstCell 从第几个分量开始逐格列出；[NO_CELLS] 表示不列。
 * @property cellMeanings 各分量的含义（下标同 values），比数组短时多出来的只写 `values[i]`。
 * @property note 「参照」的文字；厂商私有和不认识的类型用深色说明卡，这里为 null。
 * @property proximityMaxRange 接近传感器的量程，用来写「5 表示远」和判断远近。
 */
data class SensorLayout(
    val family: LayoutFamily,
    val known: DataSourceId?,
    val panel: PanelKind,
    @StringRes val panelLabel: Int?,
    @StringRes val unit: Int?,
    val number: NumberStyle,
    val axisLabels: List<Int>,
    val chart: ChartKind,
    val chartAxes: Int,
    val axis: AxisPolicy,
    val referenceLines: List<Float>,
    @StringRes val thickLegend: Int?,
    val firstCell: Int,
    val cellMeanings: List<Int>,
    @StringRes val note: Int?,
    val scale: ScaleKind?,
    val rangeStyle: RangeStyle,
    val showTools: Boolean,
    val calibrationLabel: Boolean = false,
    val proximityMaxRange: Float? = null,
) {
    val channelMode: Boolean get() = chart == ChartKind.CHANNEL

    val hasCells: Boolean get() = firstCell != NO_CELLS

    companion object {
        const val NO_CELLS = Int.MAX_VALUE
    }
}

/** 主读数区的数值：合成值、w 或第一个分量。数组不够长或含非有限值时为 null。纯函数。 */
fun panelValue(layout: SensorLayout, values: List<Float>): Float? = when (layout.panel) {
    PanelKind.MAGNITUDE -> magnitude(values)
    PanelKind.QUATERNION_W -> quaternionW(values)
    PanelKind.SCALAR -> values.firstOrNull()?.takeIf { it.isFinite() }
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

/** 曲线历史用的读数：四元数版式只有 x、y、z 时补上 w，其余原样。 */
fun historyValues(layout: SensorLayout, values: FloatArray): FloatArray {
    if (layout.chart != ChartKind.QUATERNION || values.size >= 4) return values
    val w = quaternionW(values.toList()) ?: Float.NaN
    return FloatArray(4) { if (it < values.size) values[it] else if (it == 3) w else Float.NaN }
}

/**
 * 接近传感器的远近。多数手机只报两档：近时报 0（或很小的值），远时报量程最大值。
 * 读数小于量程即为「近」；量程无效时判断不了，返回 null，界面只显示数值。
 */
fun proximityIsNear(distance: Float, maximumRange: Float?): Boolean? {
    if (maximumRange == null || !maximumRange.isFinite() || maximumRange <= 0f || !distance.isFinite()) return null
    return distance < maximumRange
}

/** 刻度条上圆点的位置（0..1，未裁剪）。 */
fun scalePosition(kind: ScaleKind, value: Float): Float = when (kind) {
    ScaleKind.ACCELERATION -> value / 20f
    ScaleKind.MAGNETIC -> value / 120f
    ScaleKind.LIGHT -> kotlin.math.log10(value.coerceAtLeast(1f)) / 5f
}

object SensorLayouts {

    /** 曲线最多保存多少个通道（厂商私有可能有几十个分量）。超出的格子照样显示，只是不能选来画曲线。 */
    const val MAX_CHANNELS = 64

    /** 和 [SensorTypes] 里的写法一致，判断「是不是单位四元数」。 */
    private val QUATERNION_AXES = listOf(R.string.axis_qx, R.string.axis_qy, R.string.axis_qz, R.string.axis_qw)

    private val XYZ = listOf(R.string.axis_x, R.string.axis_y, R.string.axis_z)

    /**
     * 版式。
     *
     * - 稿子里的九种只用于 [SourceKey.Builtin]（默认实例）：同类型的其他实例可能是调试用的、或含义不同的
     *   （AOSP 的「Gyroscope Bias (debug)」也报类型 1），按通用版式更稳妥。
     * - 其余标准类型按 [SensorTypeInfo.primary] 和分量含义来；不认识的编号、厂商私有只列原始数组。
     *
     * @param typeInfo 类型说明；厂商私有和不认识的类型为 null。
     * @param maximumRange 系统报告的量程（接近传感器用）。
     */
    fun of(key: SourceKey, type: Int, typeInfo: SensorTypeInfo?, maximumRange: Float?): SensorLayout {
        val known = key.builtinId?.takeIf { it in KNOWN_IDS }
        if (known != null) return known(known, maximumRange)
        return when {
            SensorTypes.isVendorType(type) -> raw(LayoutFamily.VENDOR)
            typeInfo == null -> raw(LayoutFamily.UNKNOWN_TYPE)
            else -> generic(typeInfo)
        }
    }

    private val KNOWN_IDS = setOf(
        DataSourceId.ACCELEROMETER, DataSourceId.LINEAR_ACCELERATION, DataSourceId.GRAVITY,
        DataSourceId.GYROSCOPE, DataSourceId.ROTATION_VECTOR, DataSourceId.MAGNETIC_FIELD,
        DataSourceId.LIGHT, DataSourceId.PRESSURE, DataSourceId.PROXIMITY,
    )

    private fun threeAxis(
        id: DataSourceId,
        @StringRes label: Int,
        decimals: Int,
        lo: Float,
        hi: Float,
        references: List<Float> = listOf(0f),
        scale: ScaleKind? = null,
    ) = SensorLayout(
        family = LayoutFamily.KNOWN,
        known = id,
        panel = PanelKind.MAGNITUDE,
        panelLabel = label,
        unit = id.unit,
        number = NumberStyle(decimals),
        axisLabels = XYZ,
        chart = ChartKind.AXES_WITH_MAGNITUDE,
        chartAxes = 3,
        axis = AxisPolicy.Fixed(lo, hi),
        referenceLines = references,
        thickLegend = R.string.datasource_legend_magnitude,
        firstCell = SensorLayout.NO_CELLS,
        cellMeanings = emptyList(),
        note = id.reference,
        scale = scale,
        rangeStyle = RangeStyle.SYMMETRIC,
        showTools = true,
        calibrationLabel = id == DataSourceId.MAGNETIC_FIELD,
    )

    private fun scalar(
        id: DataSourceId,
        @StringRes label: Int,
        number: NumberStyle,
        axis: AxisPolicy,
        references: List<Float> = emptyList(),
        scale: ScaleKind? = null,
        proximityMaxRange: Float? = null,
    ) = SensorLayout(
        family = LayoutFamily.KNOWN,
        known = id,
        panel = PanelKind.SCALAR,
        panelLabel = label,
        unit = id.unit,
        number = number,
        axisLabels = emptyList(),
        chart = ChartKind.AXES,
        chartAxes = 1,
        axis = axis,
        referenceLines = references,
        thickLegend = null,
        firstCell = SensorLayout.NO_CELLS,
        cellMeanings = emptyList(),
        note = id.reference,
        scale = scale,
        rangeStyle = RangeStyle.FROM_ZERO,
        showTools = true,
        proximityMaxRange = proximityMaxRange,
    )

    /** v2 稿 Data*.dc.html 的九种。精度、纵轴、参考线照稿子；加速度计和重力多一条 9.81 的参考线。 */
    private fun known(id: DataSourceId, maximumRange: Float?): SensorLayout = when (id) {
        DataSourceId.ACCELEROMETER -> threeAxis(
            id, R.string.datasource_magnitude_a, 2, -4f, 12f, listOf(0f, GRAVITY), ScaleKind.ACCELERATION,
        )
        DataSourceId.LINEAR_ACCELERATION -> threeAxis(id, R.string.datasource_magnitude_a, 2, -3f, 3f)
        DataSourceId.GRAVITY -> threeAxis(id, R.string.datasource_magnitude_g, 2, -4f, 12f, listOf(0f, GRAVITY))
        DataSourceId.GYROSCOPE -> threeAxis(id, R.string.datasource_magnitude_omega, 3, -1f, 1f)
        DataSourceId.MAGNETIC_FIELD ->
            threeAxis(id, R.string.datasource_magnitude_b, 1, -60f, 100f, scale = ScaleKind.MAGNETIC)
        DataSourceId.ROTATION_VECTOR -> SensorLayout(
            family = LayoutFamily.KNOWN,
            known = id,
            panel = PanelKind.QUATERNION_W,
            panelLabel = R.string.datasource_scalar_w,
            unit = null,
            number = NumberStyle(3),
            axisLabels = QUATERNION_AXES.take(3),
            chart = ChartKind.QUATERNION,
            chartAxes = 4,
            axis = AxisPolicy.Fixed(-1f, 1f),
            referenceLines = listOf(0f),
            thickLegend = R.string.datasource_legend_w,
            firstCell = SensorLayout.NO_CELLS,
            cellMeanings = emptyList(),
            note = id.reference,
            scale = null,
            rangeStyle = RangeStyle.SYMMETRIC,
            showTools = true,
        )
        DataSourceId.LIGHT -> scalar(
            id, R.string.axis_illuminance, NumberStyle(0, extraDecimalBelowTen = true), AxisPolicy.Light,
            scale = ScaleKind.LIGHT,
        )
        DataSourceId.PRESSURE -> scalar(id, R.string.axis_pressure, NumberStyle(2), AxisPolicy.Pressure)
        DataSourceId.PROXIMITY -> {
            val max = maximumRange?.takeIf { it.isFinite() && it > 0f }
            scalar(
                id, R.string.axis_distance, NumberStyle(null),
                axis = if (max != null) AxisPolicy.Proximity(max) else AxisPolicy.Nice(minSpanFor(R.string.unit_cm)),
                references = listOf(0f),
                proximityMaxRange = max,
            )
        }
        else -> error("不是有稿子的传感器：$id")
    }

    /** 按单位定主读数的小数位；没有单位（含义不明）时自动。 */
    internal fun numberFor(@StringRes unit: Int?): NumberStyle = when (unit) {
        R.string.unit_m_s2, R.string.unit_hpa -> NumberStyle(2)
        R.string.unit_rad_s -> NumberStyle(3)
        R.string.unit_micro_tesla, R.string.unit_celsius, R.string.unit_percent, R.string.unit_degree ->
            NumberStyle(1)
        R.string.unit_lux -> NumberStyle(0, extraDecimalBelowTen = true)
        R.string.unit_steps, R.string.unit_bpm -> NumberStyle(0)
        else -> NumberStyle(null)
    }

    /**
     * 自动纵轴的最小宽度，按单位给，大约是这类传感器静止时噪声的几十倍（陀螺仪噪声约 0.001 rad/s，
     * 纵轴至少 0.2 rad/s 宽）。不知道单位时为 0，只按 [niceSpan] 自己的规则。
     */
    internal fun minSpanFor(@StringRes unit: Int?): Float = when (unit) {
        R.string.unit_m_s2 -> 1f
        R.string.unit_rad_s -> 0.2f
        R.string.unit_micro_tesla, R.string.unit_degree, R.string.unit_percent, R.string.unit_steps,
        R.string.unit_bpm -> 10f
        R.string.unit_celsius, R.string.unit_hpa, R.string.unit_cm -> 2f
        R.string.unit_lux -> 50f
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
            panelLabel = null,
            unit = info.unit,
            number = numberFor(info.unit),
            axisLabels = emptyList(),
            chart = ChartKind.CHANNEL,
            chartAxes = 0,
            axis = AxisPolicy.Nice(minSpanFor(info.unit)),
            referenceLines = emptyList(),
            thickLegend = null,
            firstCell = 0,
            cellMeanings = info.axes,
            note = R.string.datasource_generic_reference,
            scale = null,
            rangeStyle = RangeStyle.PLAIN,
            showTools = true,
        )
        val axes = info.axes
        return when {
            // 单位四元数：游戏旋转向量、地磁旋转向量、旋转向量的其他实例
            axes.size >= 4 && axes.take(4) == QUATERNION_AXES -> base.copy(
                panel = PanelKind.QUATERNION_W,
                panelLabel = R.string.datasource_scalar_w,
                unit = null,
                number = NumberStyle(3),
                axisLabels = QUATERNION_AXES.take(3),
                chart = ChartKind.QUATERNION,
                chartAxes = 4,
                axis = AxisPolicy.Fixed(-1f, 1f),
                referenceLines = listOf(0f),
                thickLegend = R.string.datasource_legend_w,
                firstCell = 4,
                rangeStyle = RangeStyle.SYMMETRIC,
            )
            // 三轴（未校准的加速度计、陀螺仪、磁力计）：后面的偏差估计逐格列出
            info.primary == PrimaryValue.MAGNITUDE -> base.copy(
                panel = PanelKind.MAGNITUDE,
                panelLabel = R.string.datasource_magnitude,
                axisLabels = axes.take(3).ifEmpty { XYZ },
                chart = ChartKind.AXES_WITH_MAGNITUDE,
                chartAxes = 3,
                referenceLines = listOf(0f),
                thickLegend = R.string.datasource_legend_magnitude,
                firstCell = 3,
                rangeStyle = RangeStyle.SYMMETRIC,
            )
            // 单值（温度、湿度、铰链角度、步数……）：第一个分量做主读数，其余逐格列出
            info.primary == PrimaryValue.FIRST -> base.copy(
                panel = PanelKind.SCALAR,
                panelLabel = axes.firstOrNull() ?: R.string.datasource_value,
                chart = ChartKind.AXES,
                chartAxes = 1,
                firstCell = 1,
                rangeStyle = if (info.unit in NON_NEGATIVE_UNITS) RangeStyle.FROM_ZERO else RangeStyle.PLAIN,
            )
            // 没有主读数、分量不超过三个（方向、各种事件）：逐格列出，三条线都画
            axes.size in 1..3 -> base.copy(
                chart = ChartKind.AXES,
                chartAxes = axes.size,
            )
            // 分量多（6 自由度、头部追踪、部分轴）或含义不明：点格子切换通道
            else -> base
        }
    }

    private fun raw(family: LayoutFamily) = SensorLayout(
        family = family,
        known = null,
        panel = PanelKind.NONE,
        panelLabel = null,
        unit = null,
        number = NumberStyle(null),
        axisLabels = emptyList(),
        chart = ChartKind.CHANNEL,
        chartAxes = 0,
        axis = AxisPolicy.Nice(),
        referenceLines = emptyList(),
        thickLegend = null,
        firstCell = 0,
        cellMeanings = emptyList(),
        note = null,
        scale = null,
        rangeStyle = RangeStyle.PLAIN,
        showTools = false,
    )

    /** 标准重力，加速度计、重力曲线上的参考线。 */
    const val GRAVITY = 9.81f
}
