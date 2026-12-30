package dev.toolbox.core.measure

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * 方向角（手机顶边指向的方位，0 = 北，顺时针到 360）。纯函数，不依赖 Android，首页和指南针共用。
 *
 * 两个入口的结果都是**磁北**方向角；要真北，加上当地磁偏角（东偏为正）后用 [AngleMath.normalize]。
 * 算法和 `SensorManager.getRotationMatrix*` + `getOrientation` 的方位角一致，手机越接近平放越准；
 * 手机竖直立起时方位角没有定义，返回 null。
 */
object HeadingMath {

    /**
     * 由旋转向量传感器（TYPE_ROTATION_VECTOR）的读数算磁北方向角。
     *
     * @param values 系统给的数组：x、y、z，可能还有 w（cos(θ/2)）和精度估计。没有 w 时按单位四元数补出来。
     * @return 0 ≤ 方向角 < 360；读数不足三个分量、含 NaN / 无穷大或手机竖直时返回 null。
     */
    fun fromRotationVector(values: FloatArray): Float? = withQuaternion(values, ::fromQuaternion)

    /** 姿态仪还需要同一读数的「向上」方向。校验和补 w 只做一次，不额外分配四元数。 */
    internal inline fun <T> withQuaternion(values: FloatArray, read: (x: Double, y: Double, z: Double, w: Double) -> T): T? {
        if (values.size < 3) return null
        for (i in 0 until minOf(4, values.size)) if (!values[i].isFinite()) return null
        val x = values[0].toDouble()
        val y = values[1].toDouble()
        val z = values[2].toDouble()
        val w = if (values.size >= 4) values[3].toDouble() else sqrt((1.0 - x * x - y * y - z * z).coerceAtLeast(0.0))
        return read(x, y, z, w)
    }

    internal fun fromQuaternion(x: Double, y: Double, z: Double, w: Double): Float? =
        azimuth(x, y, z, w).takeIf { it.isFinite() }

    /** 用于原始数值列，竖直时直接给出缺测记号，省去中间对象。 */
    internal fun azimuth(x: Double, y: Double, z: Double, w: Double): Float {
        // 旋转矩阵（设备 → 世界）的 R[0][1] 和 R[1][1]，见 SensorManager.getRotationMatrixFromVector
        val r01 = 2 * x * y - 2 * z * w
        val r11 = 1 - 2 * x * x - 2 * z * z
        if (vertical(r01, r11)) return Float.NaN
        return AngleMath.normalize(Math.toDegrees(atan2(r01, r11)).toFloat())
    }

    /**
     * 没有旋转向量传感器时的退路：由重力方向（加速度计，最好先低通）和地磁场（磁力计）算磁北方向角。
     * 和 `SensorManager.getRotationMatrix` 同一算法。
     *
     * @return 0 ≤ 方向角 < 360；两个向量接近平行（自由落体、在磁极附近、读数为 0）或含 NaN / 无穷大时返回 null。
     */
    fun fromAccelerometerAndMagnetometer(
        ax: Float, ay: Float, az: Float,
        mx: Float, my: Float, mz: Float,
    ): Float? {
        if (!(ax.isFinite() && ay.isFinite() && az.isFinite() && mx.isFinite() && my.isFinite() && mz.isFinite())) {
            return null
        }
        val gx = ax.toDouble()
        val gy = ay.toDouble()
        val gz = az.toDouble()
        val ex = mx.toDouble()
        val ey = my.toDouble()
        val ez = mz.toDouble()
        // H = E × A：指向东
        var hx = ey * gz - ez * gy
        var hy = ez * gx - ex * gz
        var hz = ex * gy - ey * gx
        val normH = sqrt(hx * hx + hy * hy + hz * hz)
        val normA = sqrt(gx * gx + gy * gy + gz * gz)
        if (normA < 1e-6 || normH < MIN_EAST * normA) return null
        hx /= normH; hy /= normH; hz /= normH
        val nx = gx / normA
        val ny = gy / normA
        val nz = gz / normA
        // M = A × H：指向北（水平分量）
        val my2 = nz * hx - nx * hz
        if (vertical(hy, my2)) return null
        return AngleMath.normalize(Math.toDegrees(atan2(hy, my2)).toFloat())
    }

    /** 同上，直接收两个传感器的 values 数组。 */
    fun fromAccelerometerAndMagnetometer(gravity: FloatArray, magnetic: FloatArray): Float? {
        if (gravity.size < 3 || magnetic.size < 3) return null
        return fromAccelerometerAndMagnetometer(
            gravity[0], gravity[1], gravity[2],
            magnetic[0], magnetic[1], magnetic[2],
        )
    }

    /**
     * 八方位的序号：0 北、1 东北、2 东、3 东南、4 南、5 西南、6 西、7 西北。
     * 每个方位占 45°，以正方位为中心（337.5°–22.5° 是北）。
     */
    fun octant(heading: Float): Int = (Math.round(AngleMath.normalize(heading) / 45f) % 8)

    // 任一分量已达阈值时长度一定够。临界值仍用 hypot，和原判据逐位一致。
    private fun vertical(x: Double, y: Double): Boolean =
        abs(x) < MIN_HORIZONTAL && abs(y) < MIN_HORIZONTAL && hypot(x, y) < MIN_HORIZONTAL

    /** 手机竖直时方位角的水平分量接近 0，此时不给方向。 */
    private const val MIN_HORIZONTAL = 1e-3

    /**
     * |E × A| / |A| 低于这个值（μT）时认为地磁场和重力几乎平行，方向没有定义。
     * 和 SensorManager.getRotationMatrix 的阈值同量级。
     */
    private const val MIN_EAST = 0.1
}
