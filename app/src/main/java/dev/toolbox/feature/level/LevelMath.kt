package dev.toolbox.feature.level

import dev.toolbox.core.measure.NO_READING_TEXT
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 水平仪自己的小计算：置零、判定、气泡落点、读数格式。纯函数。 */
internal object LevelMath {

    /** 平放模式的量程：总倾角超过它就不给读数。 */
    const val RANGE_DEGREES = 45f

    /**
     * 「太斜了」的回差：超出 [RANGE_DEGREES] 后要回到这么多度以内才重新给读数。
     * 读数在 45° 附近抖动时提示不会一直出现、消失。
     */
    const val STEEP_HYSTERESIS_DEGREES = 1.5f

    /**
     * 现在算不算超出量程（「太斜了」）。[wasSteep] 是上一次的判定：没超出时过了 [RANGE_DEGREES] 才算超出，
     * 已经超出时要回到 [RANGE_DEGREES] − [STEEP_HYSTERESIS_DEGREES] 以内才算回来。NaN 不算超出（和以前一样，读数写「—」）。
     */
    fun tooSteep(totalDegrees: Float, wasSteep: Boolean): Boolean {
        if (totalDegrees.isNaN()) return false
        val limit = if (wasSteep) RANGE_DEGREES - STEEP_HYSTERESIS_DEGREES else RANGE_DEGREES
        return totalDegrees > limit
    }

    /**
     * 调平触感的离开阈值：总倾角到这么大才算离开了水平，下次回到水平才再振一下。
     * 进入阈值就是 [isLevel]（显示 0.4° 以内），两者之间的回差挡住读数在 0.5° 附近的抖动和马达自己的振动。
     */
    const val LEAVE_LEVEL_DEGREES = 1.0f

    /** 原型的气泡灵敏度：350 的仪表区里每度 32。 */
    const val BUBBLE_UNITS_PER_DEGREE = 32f

    /** 气泡中心离仪表中心最远 140（350 的仪表区里），再远就贴边。 */
    const val BUBBLE_MAX_RADIUS = 140f

    /** 原型的仪表区边长，图形尺寸都按它给出，绘制时按实际宽度等比缩放。 */
    const val STAGE_UNITS = 350f

    /**
     * 「已水平」：显示出来的倾角（保留一位小数）小于 0.5°。
     * 按显示值判定，所以不会出现读数写着 0.5° 却判定为水平的情况。
     */
    fun isLevel(totalDegrees: Float): Boolean = totalDegrees.isFinite() && (totalDegrees * 10f).roundToInt() < 5

    /**
     * 把重力向量 [g] 转到以 [reference]（置零时的重力方向）为「竖直」的坐标里：
     * 绕 reference × z 轴把 reference 转到 +z，[g] 跟着转同样的角度。
     * 置零时手机就是这个姿态，此后读数为 0。
     */
    fun relativeTo(reference: FloatArray, g: FloatArray): FloatArray {
        val rn = norm(reference)
        if (rn < 1e-6) return g.copyOf(3)
        val rx = reference[0] / rn
        val ry = reference[1] / rn
        val rz = reference[2] / rn
        // 旋转轴 k = r × z = (ry, −rx, 0)
        var kx = ry
        var ky = -rx
        val s = sqrt(kx * kx + ky * ky)
        if (s < 1e-9) return g.copyOf(3)
        kx /= s
        ky /= s
        val cos = rz.coerceIn(-1.0, 1.0)
        val sin = s
        val vx = g[0].toDouble()
        val vy = g[1].toDouble()
        val vz = g[2].toDouble()
        // Rodrigues：v cos + (k × v) sin + k (k·v)(1 − cos)，k 的 z 分量为 0
        val cx = ky * vz
        val cy = -kx * vz
        val cz = kx * vy - ky * vx
        val dot = kx * vx + ky * vy
        return floatArrayOf(
            (vx * cos + cx * sin + kx * dot * (1 - cos)).toFloat(),
            (vy * cos + cy * sin + ky * dot * (1 - cos)).toFloat(),
            (vz * cos + cz * sin).toFloat(),
        )
    }

    /**
     * 气泡中心相对仪表中心的位置，单位是 350 边长仪表区里的长度，y 向下为正（屏幕坐标）。
     * 气泡跑向高的一边：右边高 → 向右，顶边高 → 向上。离中心超过 [BUBBLE_MAX_RADIUS] 时沿原方向贴边。
     */
    fun bubbleOffset(xDegrees: Float, yDegrees: Float): Pair<Float, Float> {
        // 没有有效读数时气泡停在中心，不画到 NaN 坐标上
        if (!xDegrees.isFinite() || !yDegrees.isFinite()) return 0f to 0f
        var dx = xDegrees * BUBBLE_UNITS_PER_DEGREE
        var dy = -yDegrees * BUBBLE_UNITS_PER_DEGREE
        val r = hypot(dx, dy)
        if (r > BUBBLE_MAX_RADIUS) {
            dx *= BUBBLE_MAX_RADIUS / r
            dy *= BUBBLE_MAX_RADIUS / r
        }
        return dx to dy
    }

    /**
     * 圆心 ([cx], [cy]) 到状态标签边缘的最近距离（像素）。标签是两端半圆的长条：左上角 ([left], [top])，
     * 宽 [width]、高 [height]。距离 = 圆心到两端半圆圆心连线（一条水平线段）的距离 − 半径 [height] / 2；
     * 圆心在标签里面时是负数。
     */
    fun chipClearance(cx: Float, cy: Float, left: Float, top: Float, width: Float, height: Float): Float {
        val r = height / 2f
        val start = left + r
        val end = max(start, left + width - r)
        val nearestX = cx.coerceIn(start, end)
        return hypot(cx - nearestX, cy - (top + r)) - r
    }

    /** 带符号的一位小数：「+1.2°」「−0.8°」，四舍五入后为 0 时写「0.0°」。负号用 U+2212。NaN / 无穷大写「—」。 */
    fun formatSigned(degrees: Float): String {
        if (!degrees.isFinite()) return NO_READING_TEXT
        val tenths = (degrees * 10f).roundToInt()
        val body = String.format(Locale.ROOT, "%.1f°", abs(tenths) / 10f)
        return when {
            tenths > 0 -> "+$body"
            tenths < 0 -> "−$body"
            else -> body
        }
    }

    /** 不带符号的一位小数：「1.2°」。NaN / 无穷大写「—」。 */
    fun formatMagnitude(degrees: Float): String =
        if (!degrees.isFinite()) {
            NO_READING_TEXT
        } else {
            String.format(Locale.ROOT, "%.1f°", abs((degrees * 10f).roundToInt()) / 10f)
        }

    private fun norm(v: FloatArray): Double {
        val x = v[0].toDouble()
        val y = v[1].toDouble()
        val z = v[2].toDouble()
        return sqrt(x * x + y * y + z * z)
    }
}
