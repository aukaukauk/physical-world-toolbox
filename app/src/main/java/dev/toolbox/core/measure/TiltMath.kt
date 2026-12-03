package dev.toolbox.core.measure

import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 手机相对水平面的倾斜，单位度。
 *
 * @property x 左右：右边缘比左边缘高时为正。数值是机身左右方向那条边相对水平面的坡度。
 * @property y 前后：顶边（听筒一侧）比底边高时为正。数值是机身上下方向那条边相对水平面的坡度。
 * @property total 屏幕法线和竖直方向的夹角：屏幕朝上平放为 0，竖直立起为 90，屏幕朝下为 180。
 *   小角度时约等于 `sqrt(x² + y²)`。
 */
data class Tilt(val x: Float, val y: Float, val total: Float)

/** 由重力方向算倾角。纯函数，不依赖 Android，首页和水平仪共用。 */
object TiltMath {

    /**
     * 由重力向量（重力传感器读数，或静止时的加速度计读数，单位不限）算倾角。
     *
     * Android 的约定：屏幕朝上静止平放时读数约为 (0, 0, +9.81)，即读数指向「上」。
     * 气泡总是跑向高的一边，所以水平仪画气泡时 x 向右为正、y 向上为正（屏幕坐标要取反）。
     *
     * @return 向量长度几乎为 0（自由落体、还没有读数）或含 NaN / 无穷大时返回 null。
     */
    fun fromGravity(gx: Float, gy: Float, gz: Float): Tilt? {
        if (!gx.isFinite() || !gy.isFinite() || !gz.isFinite()) return null
        val x = gx.toDouble()
        val y = gy.toDouble()
        val z = gz.toDouble()
        val norm = sqrt(x * x + y * y + z * z)
        // 写成「不大于等于」：norm 是 NaN 时也返回 null
        if (!(norm >= MIN_NORM)) return null
        return Tilt(
            x = Math.toDegrees(atan2(x, sqrt(y * y + z * z))).toFloat(),
            y = Math.toDegrees(atan2(y, sqrt(x * x + z * z))).toFloat(),
            total = Math.toDegrees(atan2(sqrt(x * x + y * y), z)).toFloat(),
        )
    }

    /** 同 [fromGravity]，直接收传感器的 values 数组（至少三个分量）。 */
    fun fromGravity(values: FloatArray): Tilt? =
        if (values.size < 3) null else fromGravity(values[0], values[1], values[2])

    private const val MIN_NORM = 1e-3
}
