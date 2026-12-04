package dev.toolbox.feature.gmeter

import java.util.Locale
import kotlin.math.abs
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
        if (values.size < 3) return null
        for (i in 0 until 3) if (!values[i].isFinite()) return null
        return GVector(toG(values[0]), toG(values[1]), toG(values[2]))
    }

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
    fun ballPosition(xG: Float, yG: Float): Pair<Float, Float> {
        val r = sqrt(xG * xG + yG * yG)
        if (r <= BALL_LIMIT_G || r == 0f) return xG to yG
        val k = BALL_LIMIT_G / r
        return xG * k to yG * k
    }

    /** g 值，两位小数，负号用 U+2212；取整后是 0 时不带负号。 */
    fun format(g: Float): String {
        val s = String.format(Locale.ROOT, "%.2f", g)
        return if (s == "-0.00") "0.00" else s.replace('-', '−')
    }
}

/** 三轴加速度，单位 g（手机坐标：x 向右、y 向手机顶边、z 垂直屏幕向外）。 */
data class GVector(val x: Float, val y: Float, val z: Float) {
    val total: Float get() = GMeterMath.magnitude(x, y, z)
}

/**
 * 峰值：本次打开（或上次清零）以来每条原始读数的合成值里最大的那个，单位 g；有一条读数顶到量程就记下来。
 * 不可变，[add] 返回新值。
 */
data class GPeak(val maxG: Float? = null, val saturated: Boolean = false) {

    /** 加一条读数：[totalG] 是这条的合成值（g），[saturated] 是这条有没有顶到量程。非有限值不计。 */
    fun add(totalG: Float, saturated: Boolean): GPeak {
        if (!totalG.isFinite()) return this
        val max = maxG
        val newMax = if (max == null || totalG > max) totalG else max
        val newSaturated = this.saturated || saturated
        return if (newMax == max && newSaturated == this.saturated) this else GPeak(newMax, newSaturated)
    }
}
