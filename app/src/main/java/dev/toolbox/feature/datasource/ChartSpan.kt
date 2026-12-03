package dev.toolbox.feature.datasource

import dev.toolbox.core.source.HistorySnapshot
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** 曲线纵轴的两端。由 ViewModel 算好交给图表（固定范围），图例里写成「纵轴 lo 到 hi」。 */
data class ChartSpan(val lo: Float, val hi: Float)

/**
 * 纵轴范围。纯函数，单元测试覆盖。
 *
 * @param dataMin 窗口里要画的那几条线的最小值；没有数据时为 null。
 * @param references 参考线，自动范围时也包进去。
 * @return 没有数据又不是固定范围时为 null（图表显示「还没有数据」，图例不写纵轴）。
 */
fun resolveSpan(policy: AxisPolicy, dataMin: Float?, dataMax: Float?, references: List<Float> = emptyList()): ChartSpan? {
    if (policy is AxisPolicy.Fixed) return ChartSpan(policy.lo, policy.hi)
    if (policy is AxisPolicy.Proximity) {
        val over = dataMax?.takeIf { it.isFinite() && it > policy.maxRange }
        return ChartSpan(-1f, (over?.let { ceil(it) } ?: policy.maxRange) + 1f)
    }
    val lo = dataMin?.takeIf { it.isFinite() } ?: return null
    val hi = dataMax?.takeIf { it.isFinite() } ?: return null
    return when (policy) {
        AxisPolicy.Light -> ChartSpan(0f, niceCeiling(hi, LIGHT_MIN_TOP))
        AxisPolicy.Pressure -> {
            val mid = (lo + hi) / 2f
            val span = maxOf(PRESSURE_MIN_SPAN, (hi - lo) * 1.2f)
            ChartSpan(
                floor((mid - span / 2f) / PRESSURE_STEP) * PRESSURE_STEP,
                ceil((mid + span / 2f) / PRESSURE_STEP) * PRESSURE_STEP,
            )
        }
        is AxisPolicy.Nice -> {
            val refs = references.filter { it.isFinite() }
            niceSpan(minOf(lo, refs.minOrNull() ?: lo), maxOf(hi, refs.maxOrNull() ?: hi), policy.minSpan)
        }
        is AxisPolicy.Fixed, is AxisPolicy.Proximity -> error("上面已经返回")
    }
}

/**
 * 自动范围：先保证至少有中间值的 10% 宽、至少 [minSpan] 宽（读数几乎不变时不把噪声放大成满屏锯齿；
 * 恒为 0 时取 −1 到 1），再按 1 / 2 / 2.5 / 5 × 10ⁿ 的步长大约分成四格，两端取步长的整数倍。
 * 在 0 附近抖的读数（静止的陀螺仪）放大后以 0 为中心，两端对称。
 */
fun niceSpan(lo: Float, hi: Float, minSpan: Float = 0f): ChartSpan {
    val mid = (lo + hi) / 2f
    val own = when {
        mid != 0f -> maxOf(abs(mid) * 0.1f, MIN_NICE_SPAN)
        hi > lo -> MIN_NICE_SPAN
        else -> 2f
    }
    val least = maxOf(own, minSpan.takeIf { it.isFinite() } ?: 0f)
    var a = lo
    var b = hi
    if (b - a < least) {
        val centre = if (lo >= -least / 2f && hi <= least / 2f) 0f else mid
        a = centre - least / 2f
        b = centre + least / 2f
    }
    val step = niceStep((b - a) / 4f)
    return ChartSpan(floor(a / step) * step, ceil(b / step) * step)
}

/** 不小于 [x] 的「好读」步长。 */
fun niceStep(x: Float): Float {
    if (!x.isFinite() || x <= 0f) return 1f
    val exp = floor(log10(x.toDouble()))
    val base = 10.0.pow(exp)
    val f = x / base
    val nice = when {
        f <= 1.0 -> 1.0
        f <= 2.0 -> 2.0
        f <= 2.5 -> 2.5
        f <= 5.0 -> 5.0
        else -> 10.0
    }
    return (nice * base).toFloat()
}

/** 不小于 [value]、不小于 [minimum] 的 1 / 2 / 5 × 10ⁿ（光线纵轴的上端：600、1000、2000、5000……）。 */
fun niceCeiling(value: Float, minimum: Float): Float {
    if (!value.isFinite() || value <= minimum) return minimum
    var base = 10.0.pow(floor(log10(value.toDouble())))
    while (true) {
        for (m in doubleArrayOf(1.0, 2.0, 5.0)) {
            val c = m * base
            if (c >= value) return c.toFloat()
        }
        base *= 10.0
    }
}

/**
 * 要画的那几条线在窗口里的最小 / 最大值。
 *
 * @param axes 画哪几个分量。
 * @param withMagnitude 合成值那条粗线也算进去。
 */
fun HistorySnapshot.extent(axes: IntRange, withMagnitude: Boolean): Pair<Float, Float>? {
    var lo = Float.POSITIVE_INFINITY
    var hi = Float.NEGATIVE_INFINITY
    val range = axes.first.coerceAtLeast(0)..minOf(axes.last, this.axes - 1)
    for (i in 0 until size) {
        for (a in range) {
            val v = valueAt(i, a)
            if (v.isFinite()) {
                if (v < lo) lo = v
                if (v > hi) hi = v
            }
        }
        if (withMagnitude) {
            val m = magnitudeAt(i)
            if (m.isFinite()) {
                if (m < lo) lo = m
                if (m > hi) hi = m
            }
        }
    }
    return if (lo <= hi) lo to hi else null
}

/** 某个版式在当前历史下的纵轴。[channel] 是通道版式选中的分量。 */
fun chartSpan(layout: SensorLayout, snapshot: HistorySnapshot, channel: Int): ChartSpan? {
    if (layout.axis is AxisPolicy.Fixed) return resolveSpan(layout.axis, null, null)
    val extent = when (layout.chart) {
        ChartKind.AXES_WITH_MAGNITUDE -> snapshot.extent(0..2, withMagnitude = true)
        ChartKind.AXES -> snapshot.extent(0 until layout.chartAxes, withMagnitude = false)
        ChartKind.QUATERNION -> snapshot.extent(0..3, withMagnitude = false)
        ChartKind.CHANNEL -> {
            val c = channel.coerceIn(0, (snapshot.axes - 1).coerceAtLeast(0))
            snapshot.extent(c..c, withMagnitude = false)
        }
    }
    return resolveSpan(layout.axis, extent?.first, extent?.second, layout.referenceLines)
}

private const val MIN_NICE_SPAN = 1e-3f
private const val LIGHT_MIN_TOP = 600f
private const val PRESSURE_MIN_SPAN = 1.5f
private const val PRESSURE_STEP = 0.5f
