package dev.toolbox.feature.attitude

import dev.toolbox.core.fixed
import dev.toolbox.core.measure.AngleMath
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.source.MOTION_PX_PER_DP
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 姿态角（度）。约定把手机当飞机：平放、屏幕朝上是零位，顶边是机头。
 *
 * @property pitch 俯仰：顶边抬起为正，−90…90。
 * @property roll 横滚：右边沉下为正，−180…180（屏幕朝下时接近 ±180）。
 * @property heading 航向：顶边指向的磁北方位角，0…360；手机接近竖直、算不出时为 null。
 */
data class Attitude(val pitch: Float, val roll: Float, val heading: Float?)

/**
 * 旋转向量（TYPE_ROTATION_VECTOR）→ 俯仰、横滚。纯函数，不依赖 Android，单元测试覆盖。航向用
 * [dev.toolbox.core.measure.HeadingMath.fromRotationVector]，和指南针同一个算法。
 *
 * 做法：从四元数算出「竖直向上」在手机坐标里的方向 u（旋转矩阵第三行，见 `SensorManager.getRotationMatrixFromVector`），
 * 俯仰 = asin(u_y)，横滚 = atan2(−u_x, u_z)。u 和四元数的正负号无关（q 和 −q 是同一个姿态），
 * 也正好是要平滑的量：三个分量连续，过 ±180° 不跳。
 */
object AttitudeMath {

    /** 俯仰超过这个角度（手机接近竖直）时，横滚和航向没有意义：显示「—」。 */
    const val NEAR_VERTICAL_DEGREES = 80f

    /** 地平线图上俯仰 1° 挪多少 dp；横滚 1° 时离中心最远的角（约 223 dp）也挪这么多。 */
    const val HORIZON_DP_PER_DEGREE = 4f

    /** 两个姿态画在地平线图上，动得最多的地方差多少像素（航向不画在图上）。 */
    fun pixelsBetween(a: Attitude?, b: Attitude?): Float {
        if (a == null || b == null) return if (a == b) 0f else Float.POSITIVE_INFINITY
        val degrees = abs(a.pitch - b.pitch) + abs(AngleMath.difference(a.roll, b.roll))
        return degrees * HORIZON_DP_PER_DEGREE * MOTION_PX_PER_DP
    }

    /**
     * 「竖直向上」在手机坐标里的单位向量 (x 右、y 顶边、z 屏幕外)。
     *
     * @param values 旋转向量传感器的数组：x、y、z，可能还有 w 和精度估计。没有 w 时按单位四元数补出来。
     * @return 不足三个分量或含非有限值时返回 null。
     */
    fun upVector(values: FloatArray): FloatArray? = HeadingMath.withQuaternion(values) { x, y, z, w ->
        up(x, y, z, w) { ux, uy, uz -> floatArrayOf(ux, uy, uz) }
    }

    /**
     * 录制用原始角度，竖直时不可靠的量给 NaN。保持向上向量中间的 Float 舍入，
     * 结果与先取 upVector 再算角度一致，省掉每个采样临时的向量、姿态和装箱。
     */
    internal inline fun <T> raw(values: FloatArray, read: (pitch: Float, roll: Float, heading: Float) -> T): T? =
        HeadingMath.withQuaternion(values) { x, y, z, w ->
            up(x, y, z, w) { ux, uy, uz ->
                angles(ux, uy, uz) { pitch, roll ->
                    if (isNearVertical(pitch)) read(pitch, Float.NaN, Float.NaN)
                    else read(pitch, roll, HeadingMath.azimuth(x, y, z, w))
                }
            }
        }

    /** 平滑器需要向上向量和航向各自进入滤波器。复用调用方持有的三个分量。 */
    internal inline fun project(values: FloatArray, out: FloatArray, accept: (Float?) -> Unit) {
        HeadingMath.withQuaternion(values) { x, y, z, w ->
            up(x, y, z, w) { ux, uy, uz ->
                out[0] = ux
                out[1] = uy
                out[2] = uz
                accept(HeadingMath.fromQuaternion(x, y, z, w))
            }
        }
    }

    internal inline fun <T> up(x: Double, y: Double, z: Double, w: Double, result: (Float, Float, Float) -> T): T {
        // R[6]、R[7]、R[8]
        val ux = 2 * x * z - 2 * y * w
        val uy = 2 * y * z + 2 * x * w
        val uz = 1 - 2 * x * x - 2 * y * y
        return result(ux.toFloat(), uy.toFloat(), uz.toFloat())
    }

    /**
     * 由「向上」向量（不必是单位长度，平滑后会略短）算俯仰、横滚。长度接近 0 或含非有限值时返回 null。
     * 航向另给（[heading]），这里只原样带上。
     */
    fun fromUp(up: FloatArray, heading: Float? = null): Attitude? {
        if (up.size < 3) return null
        return angles(up[0], up[1], up[2]) { pitch, roll -> Attitude(pitch, roll, heading) }
    }

    internal inline fun <T> angles(x: Float, y: Float, z: Float, result: (Float, Float) -> T): T? {
        val ux = x.toDouble()
        val uy = y.toDouble()
        val uz = z.toDouble()
        val norm = sqrt(ux * ux + uy * uy + uz * uz)
        if (!norm.isFinite() || norm < 1e-6) return null
        val pitch = Math.toDegrees(asin((uy / norm).coerceIn(-1.0, 1.0)))
        val roll = Math.toDegrees(atan2(-ux, uz))
        return result(pitch.toFloat(), roll.toFloat())
    }

    /** 手机接近竖直：横滚、航向不可信。 */
    fun isNearVertical(pitch: Float): Boolean = abs(pitch) > NEAR_VERTICAL_DEGREES

    /** 角度，一位小数，带「°」，负号用 U+2212；取整后是 0 时不带负号。 */
    fun formatAngle(degrees: Float): String {
        val s = fixed(degrees, 1)
        val text = if (s == "-0.0") "0.0" else s.replace('-', '−')
        return "$text°"
    }

    /** 航向，整数度，0…359。 */
    fun formatHeading(degrees: Float): String {
        val d = degrees.roundToInt() % 360
        return "${if (d < 0) d + 360 else d}°"
    }
}
