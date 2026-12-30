package dev.toolbox.feature.gmeter

import dev.toolbox.core.fixed
import dev.toolbox.core.measure.DialPoint
import dev.toolbox.core.source.MOTION_PX_PER_DP
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * G 值仪表的纯计算：m/s² 换成 g、合成值、峰值、格式化。不依赖 Android，单元测试覆盖。
 *
 * 加速度计量的是「比力」：手机受到的除重力以外的力除以质量。静止时它把桌面的支撑力也算进去，所以平放不动时
 * 读数是竖直向上的 1 g，自由落体时是 0。这里不扣重力，读数就是传感器给的值。
 */
object GMeterMath {

    /** 标准重力加速度（m/s²），和 `SensorManager.STANDARD_GRAVITY` 相同。 */
    const val STANDARD_GRAVITY = 9.80665f

    /** 读数到量程的这个比例以上就算「顶到量程」：实际的加速度可能更大，峰值不可信。 */
    const val SATURATION_RATIO = 0.98f

    /** 小球最远画到 1 g（外圈）处。 */
    const val BALL_LIMIT_G = 1f

    fun toG(metersPerSecondSquared: Float): Float = metersPerSecondSquared / STANDARD_GRAVITY

    /** 三个分量（任意同一单位）的合成值。 */
    fun magnitude(x: Float, y: Float, z: Float): Float = sqrt(x * x + y * y + z * z)

    /** 一条加速度计读数（m/s²，至少三个分量）换成 g 的三个分量；不足三个分量或含非有限值时返回 null。 */
    fun axesInG(values: FloatArray): GVector? {
        if (!hasThreeAxes(values)) return null
        return GVector(toG(values[0]), toG(values[1]), toG(values[2]))
    }

    /** 动画的每帧都从平滑轨迹取值。和读数检查相同的三轴，直接投影到表盘上。 */
    fun ballOf(values: FloatArray): DialPoint? {
        if (!hasThreeAxes(values)) return null
        return ballPosition(toG(values[0]), toG(values[1]))
    }

    private fun hasThreeAxes(values: FloatArray): Boolean =
        values.size >= 3 && values[0].isFinite() && values[1].isFinite() && values[2].isFinite()

    /** 任一轴的读数到了量程（[SATURATION_RATIO] × [maximumRange]，单位同读数）。量程未知（≤ 0）时返回 false。 */
    fun isSaturated(values: FloatArray, maximumRange: Float): Boolean {
        if (maximumRange <= 0f || !maximumRange.isFinite()) return false
        val limit = maximumRange * SATURATION_RATIO
        for (i in 0 until minOf(3, values.size)) if (abs(values[i]) >= limit) return true
        return false
    }

    /**
     * 小球的位置（单位 g，x 向右、y 向上为正）：手机横向、纵向两轴的读数；合成长度超过 [BALL_LIMIT_G] 时沿同一方向
     * 收到外圈上，方向不变。
     */
    fun ballPosition(xG: Float, yG: Float): DialPoint {
        val r = sqrt(xG * xG + yG * yG)
        if (r <= BALL_LIMIT_G || r == 0f) return DialPoint(xG, yG)
        val k = BALL_LIMIT_G / r
        return DialPoint(xG * k, yG * k)
    }

    /** 表盘上 1 g 有多长（dp），宁可估大。 */
    private const val DIAL_DP_PER_G = 150f

    /** 小球的两个位置（g）画出来差多少像素。 */
    fun pixelsBetween(a: DialPoint?, b: DialPoint?): Float {
        if (a == null || b == null) return if (a == b) 0f else Float.POSITIVE_INFINITY
        return hypot(a.x - b.x, a.y - b.y) * DIAL_DP_PER_G * MOTION_PX_PER_DP
    }

    /** g 值，两位小数，负号用 U+2212；取整后是 0 时不带负号。 */
    fun format(g: Float): String {
        val s = fixed(g, 2)
        return if (s == "-0.00") "0.00" else s.replace('-', '−')
    }
}

/** 三轴加速度，单位 g（手机坐标：x 向右、y 向手机顶边、z 垂直屏幕向外）。 */
data class GVector(val x: Float, val y: Float, val z: Float) {
    val total: Float get() = GMeterMath.magnitude(x, y, z)
}
