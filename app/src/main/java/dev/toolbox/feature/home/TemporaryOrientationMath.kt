package dev.toolbox.feature.home

import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * **临时文件。** 首页常用读数里的倾角和方向角。
 *
 * 水平仪和指南针的作者会提供共用的倾角 / 方向角计算；合并之后把首页改为调用共用版本，
 * 删掉这个文件和它的测试（`TemporaryOrientationMathTest`）。首页只用到下面两个函数。
 */
object TemporaryOrientationMath {

    /**
     * 倾角：手机屏幕法线（设备 z 轴）和重力方向的夹角，单位度，0..180。
     * 屏幕朝上平放是 0，竖起来是 90，屏幕朝下是 180。
     *
     * @param gravity 重力传感器（没有时用加速度计）的 x、y、z。模长为 0 时返回 null。
     */
    fun tiltDegrees(gravity: FloatArray): Float? {
        if (gravity.size < 3) return null
        val x = gravity[0].toDouble()
        val y = gravity[1].toDouble()
        val z = gravity[2].toDouble()
        val horizontal = sqrt(x * x + y * y)
        if (horizontal == 0.0 && z == 0.0) return null
        // atan2 比 acos(z / |g|) 在 0° 和 180° 附近更稳
        return Math.toDegrees(atan2(horizontal, z)).toFloat()
    }

    /**
     * 方向角：设备 y 轴（屏幕顶端）在水平面上的投影相对磁北的角度，顺时针，0 ≤ 结果 < 360。
     * 等同于 `SensorManager.getRotationMatrixFromVector` + `getOrientation` 的 azimuth，但不依赖 Android。
     *
     * @param rotationVector 旋转向量传感器的值：x、y、z，可选第 4 个分量 w（cos(θ/2)）。
     *   没有 w 时按单位四元数推算。
     */
    fun headingDegrees(rotationVector: FloatArray): Float? {
        if (rotationVector.size < 3) return null
        val x = rotationVector[0].toDouble()
        val y = rotationVector[1].toDouble()
        val z = rotationVector[2].toDouble()
        val w = if (rotationVector.size >= 4) {
            rotationVector[3].toDouble()
        } else {
            sqrt((1.0 - x * x - y * y - z * z).coerceAtLeast(0.0))
        }
        // 旋转矩阵的 R[1] 和 R[4]（行优先），azimuth = atan2(R[1], R[4])
        val r1 = 2.0 * (x * y - z * w)
        val r4 = 1.0 - 2.0 * (x * x + z * z)
        if (r1 == 0.0 && r4 == 0.0) return null
        return normalizeDegrees(Math.toDegrees(atan2(r1, r4)).toFloat())
    }

    /** 把角度换到 0 ≤ 结果 < 360。 */
    fun normalizeDegrees(degrees: Float): Float {
        val r = degrees % 360f
        val n = if (r < 0f) r + 360f else r
        // -0.000001 % 360 + 360 会得到 360.0
        return if (n >= 360f) 0f else n
    }
}
