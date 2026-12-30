package dev.toolbox.ui.components

import dev.toolbox.core.fixed
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/*
 * [ReadingChart] 的坐标轴计算：刻度取在哪几个数上、写成什么、几条线末尾的名字怎么错开。纯函数，单元测试覆盖。
 */

/** 不小于 [x] 的「好读」步长：1 / 2 / 2.5 / 5 × 10ⁿ。 */
fun niceStep(x: Float): Float {
    if (!x.isFinite() || x <= 0f) return 1f
    val base = 10.0.pow(floor(log10(x.toDouble())))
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

/** 纵轴 [lo]..[hi] 上的刻度：[step] 的整数倍，从小到大。 */
internal class AxisTicks(val step: Float, val values: FloatArray) {
    companion object {
        fun of(lo: Float, hi: Float, intervals: Int = TICK_INTERVALS): AxisTicks {
            if (!lo.isFinite() || !hi.isFinite() || hi <= lo) return AxisTicks(1f, FloatArray(0))
            val step = niceStep((hi - lo) / intervals)
            // 两端刚好是整数倍时，浮点误差不能把那一根刻度丢掉
            val slack = 1e-3
            val first = ceil(lo.toDouble() / step - slack).toLong()
            val last = floor(hi.toDouble() / step + slack).toLong()
            return AxisTicks(step, FloatArray((last - first + 1).coerceIn(0, 32).toInt()) { ((first + it) * step.toDouble()).toFloat() })
        }
    }
}

/** 纵轴大约分成几格。 */
private const val TICK_INTERVALS = 5

/** 刻度上的字：小数位刚好写得下步长；步长到千以上写「20k」；负号用 U+2212。 */
internal fun tickText(value: Float, step: Float): String {
    val thousands = step >= 1_000f
    val s = if (thousands) step / 1_000f else step
    val v = if (thousands) value / 1_000f else value
    var decimals = 0
    var scaled = s.toDouble()
    while (decimals < 6 && abs(scaled - Math.rint(scaled)) > 1e-3 * scaled) {
        scaled *= 10
        decimals++
    }
    val digits = fixed(abs(v), decimals)
    val zero = digits.all { it == '0' || it == '.' }
    return (if (v < 0 && !zero) "\u2212" else "") + digits + if (thousands && !zero) "k" else ""
}

/**
 * 几个标签的中心各想放在 [wanted]（像素），两两至少隔 [gap]，整组留在 [top]..[bottom] 里。
 * 靠得太近时往两边让，上下顺序不变。
 */
internal fun spreadLabels(
    wanted: FloatArray,
    gap: Float,
    top: Float,
    bottom: Float,
    order: IntArray = IntArray(wanted.size),
    out: FloatArray = FloatArray(wanted.size),
): FloatArray {
    // 常见只有 1～4 条线。对下标做稳定插入排序，让画布复用工作区，不再把每个下标装箱。
    for (i in wanted.indices) {
        var j = i
        while (j > 0 && wanted[order[j - 1]].compareTo(wanted[i]) > 0) {
            order[j] = order[j - 1]
            j--
        }
        order[j] = i
    }
    var floor = top
    for (i in order) {
        out[i] = maxOf(wanted[i], floor)
        floor = out[i] + gap
    }
    var ceiling = bottom
    for (j in order.indices.reversed()) {
        val i = order[j]
        out[i] = minOf(out[i], ceiling)
        ceiling = out[i] - gap
    }
    return out
}
