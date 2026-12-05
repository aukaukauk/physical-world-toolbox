package dev.toolbox.feature.carperf

import java.util.Locale
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * 车辆性能计的纯数学：机身坐标里的向量运算、过线时刻的插值、单位换算和格式化。不碰 Android，全部有单元测试。
 *
 * 向量都是机身坐标系里的三元 `DoubleArray`（加速度计的 x / y / z）。
 */
internal object PerfMath {

    /** 标准重力加速度（m/s²），g 值都按它换算。 */
    const val STANDARD_G = 9.80665

    /** 60 km/h（m/s）。 */
    const val SPEED_60 = 60.0 / 3.6

    /** 100 km/h（m/s）。 */
    const val SPEED_100 = 100.0 / 3.6

    /**
     * 按加速度形状插值时，积分 `I(t_k)` 和卫星速度差 `v_k − v_{k−1}` 之比要在这个范围里才信形状，否则退回线性插值。
     * 比例差得太多说明加速度计这一秒的数据不可用（断档、方向不对）。
     */
    const val SHAPE_RATIO_MIN = 0.3
    const val SHAPE_RATIO_MAX = 3.0

    private const val MINUS = "−"

    fun dot(a: DoubleArray, b: DoubleArray): Double = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    fun norm(a: DoubleArray): Double = sqrt(dot(a, a))

    fun cross(a: DoubleArray, b: DoubleArray): DoubleArray = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )

    /** 单位向量；长度几乎为 0 时没有方向，返回 null。 */
    fun normalized(a: DoubleArray): DoubleArray? {
        val n = norm(a)
        return if (n < 1e-9) null else doubleArrayOf(a[0] / n, a[1] / n, a[2] / n)
    }

    /** 两个向量之间的夹角（度）；任一个长度为 0 时按 0 算。 */
    fun angleDegrees(a: DoubleArray, b: DoubleArray): Double {
        val n = norm(a) * norm(b)
        if (n < 1e-12) return 0.0
        return Math.toDegrees(acos((dot(a, b) / n).coerceIn(-1.0, 1.0)))
    }

    /** [lin] 去掉沿 [up]（单位向量）的分量，剩下水平面里的部分：`lin − (lin·up)·up`。结果写进 [out]。 */
    fun horizontal(lin: DoubleArray, up: DoubleArray, out: DoubleArray = DoubleArray(3)): DoubleArray {
        val k = dot(lin, up)
        out[0] = lin[0] - k * up[0]
        out[1] = lin[1] - k * up[1]
        out[2] = lin[2] - k * up[2]
        return out
    }

    /**
     * 车的右方：`f × up`。机身坐标里 x 朝前、y 朝左、z 朝上时得到 −y，就是右边。
     * [forward] 和 [up] 都应是单位向量；两者平行时没有右方，返回 null。
     */
    fun rightOf(forward: DoubleArray, up: DoubleArray): DoubleArray? = normalized(cross(forward, up))

    /** 两次定位之间按速度线性插值，求速度到 [target] 的时刻。 */
    fun linearCrossing(tPrev: Long, vPrev: Double, tNext: Long, vNext: Double, target: Double): Long {
        val dv = vNext - vPrev
        if (dv <= 0.0) return tNext
        val frac = ((target - vPrev) / dv).coerceIn(0.0, 1.0)
        return tPrev + ((tNext - tPrev) * frac).roundToLong()
    }

    /**
     * 速度在两次定位之间越过 [target] 的时刻（纳秒）：按这一段加速度的形状插值。
     *
     * 设 `I(t) = ∫ a dt`（从 [tPrev] 起，[times] / [accel] 是这一段里的纵向加速度样本），
     * 认为 `v(t) = vPrev + (vNext − vPrev)·I(t)/I(tNext)`，取 `v(t) = target` 的时刻。这样中间换挡断档、
     * 加速度计有比例误差都不怕：只用到形状，大小由卫星速度定。
     * 样本少于两个、速度没增加、或 `I(tNext)` 不在 `(0.3, 3)×(vNext − vPrev)` 里时退回 [linearCrossing]。
     *
     * 区间两端没有样本的部分，按最近一个样本的值延伸。
     */
    fun crossingNanos(
        tPrev: Long,
        vPrev: Double,
        tNext: Long,
        vNext: Double,
        target: Double,
        times: LongArray,
        accel: DoubleArray,
        count: Int = times.size,
    ): Long {
        val linear = linearCrossing(tPrev, vPrev, tNext, vNext, target)
        val dv = vNext - vPrev
        if (dv <= 0.0 || tNext <= tPrev) return linear
        // 只取落在区间里的样本
        var first = -1
        var last = -1
        for (i in 0 until count) {
            if (times[i] in tPrev..tNext) {
                if (first < 0) first = i
                last = i
            }
        }
        if (first < 0 || last - first < 1) return linear
        // 积分点：区间起点（取第一个样本的值）、各样本、区间终点（取最后一个样本的值）
        val n = last - first + 1 + 2
        val pt = LongArray(n)
        val pa = DoubleArray(n)
        pt[0] = tPrev
        pa[0] = accel[first]
        for (i in first..last) {
            pt[i - first + 1] = times[i]
            pa[i - first + 1] = accel[i]
        }
        pt[n - 1] = tNext
        pa[n - 1] = accel[last]
        val cumulative = DoubleArray(n)
        for (i in 1 until n) {
            val h = (pt[i] - pt[i - 1]) / 1e9
            cumulative[i] = cumulative[i - 1] + (pa[i] + pa[i - 1]) * 0.5 * h
        }
        val total = cumulative[n - 1]
        if (total <= SHAPE_RATIO_MIN * dv || total >= SHAPE_RATIO_MAX * dv) return linear
        val wanted = ((target - vPrev) / dv).coerceIn(0.0, 1.0) * total
        for (i in 1 until n) {
            if (cumulative[i] >= wanted) {
                val seg = cumulative[i] - cumulative[i - 1]
                val frac = if (seg <= 0.0) 0.0 else ((wanted - cumulative[i - 1]) / seg).coerceIn(0.0, 1.0)
                return pt[i - 1] + ((pt[i] - pt[i - 1]) * frac).roundToLong()
            }
        }
        return tNext
    }

    /** m/s → km/h。 */
    fun kmh(mps: Double): Double = mps * 3.6

    /** m/s² → g。 */
    fun toG(accel: Double): Double = accel / STANDARD_G

    /** 速度（m/s）按 km/h 显示，一位小数：27.778 m/s → 「100.0」。 */
    fun formatKmh(mps: Double): String = signed(kmh(mps), 1)

    /** 速度（m/s）按整数 km/h 显示，标题里用：22.2 m/s → 「80」。 */
    fun formatKmhWhole(mps: Double): String = signed(kmh(mps), 0)

    /** 秒，两位小数：「4.32」。 */
    fun formatSeconds(seconds: Double): String = signed(seconds, 2)

    /** 计时中的秒数，一位小数：「3.2」。 */
    fun formatTimer(seconds: Double): String = signed(seconds, 1)

    /** 米，一位小数：「42.9」。 */
    fun formatMeters(meters: Double): String = signed(meters, 1)

    /** g 值，两位小数：「0.45」。 */
    fun formatG(g: Double): String = signed(g, 2)

    /** 负数用「−」，四舍五入成 0 的不带负号。 */
    private fun signed(value: Double, decimals: Int): String {
        val text = String.format(Locale.ROOT, "%.${decimals}f", abs(value))
        val zero = text.all { it == '0' || it == '.' }
        return if (value < 0 && !zero) MINUS + text else text
    }
}
