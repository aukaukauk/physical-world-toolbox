package dev.toolbox.core.measure

import dev.toolbox.core.fixed
import kotlin.math.abs
import kotlin.math.roundToInt

/** 角度在 0° / 360° 交界处的处理，单位度。纯函数，不依赖 Android。 */
object AngleMath {

    /** 归一化到 [0, 360)。 */
    fun normalize(degrees: Float): Float {
        var d = degrees % 360f
        if (d < 0f) d += 360f
        // -1e-6 % 360 + 360 在浮点下会得到 360.0
        return if (d >= 360f) 0f else d
    }

    /** 从 [from] 转到 [to] 的最短有符号角度，范围 (-180, 180]，顺时针为正。 */
    fun difference(from: Float, to: Float): Float {
        var d = (to - from) % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    /** 沿最短路径在两个角度之间插值，[fraction] 0 → [from]，1 → [to]。结果归一化到 [0, 360)。 */
    fun lerp(from: Float, to: Float, fraction: Float): Float =
        normalize(from + difference(from, to) * fraction)

    /** 带符号的一位小数：「+1.2°」「−0.8°」，四舍五入后为 0 时写「0.0°」。负号用 U+2212。NaN / 无穷大写「—」。 */
    fun formatSigned(degrees: Float): String {
        if (!degrees.isFinite()) return NO_READING_TEXT
        val tenths = (degrees * 10f).roundToInt()
        val body = "${fixed(abs(tenths) / 10f, 1)}°"
        return when {
            tenths > 0 -> "+$body"
            tenths < 0 -> "−$body"
            else -> body
        }
    }
}
