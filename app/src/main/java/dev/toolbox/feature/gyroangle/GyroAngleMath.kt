package dev.toolbox.feature.gyroangle

import dev.toolbox.core.fixed
import dev.toolbox.core.measure.NO_READING_TEXT
import kotlin.math.abs
import kotlin.math.roundToInt

/** 转角仪的纯计算和格式化。 */
object GyroAngleMath {

    /** 超过 180° 多少度才换到另一边画。 */
    private const val SIDE_HYSTERESIS = 3f

    /**
     * 图上画的角度：[turn]（−180..180）接着上一次的 [previous] 走。量一条直线时读数就停在 180° 上下，正负来回翻；
     * 多转出 [SIDE_HYSTERESIS] 以内还算在原来那一边，弧不会左右跳。返回值可以比 180° 多出这么一点。
     */
    fun follow(previous: Float, turn: Float): Float {
        val near = near(previous, turn)
        return if (abs(near) > 180f + SIDE_HYSTERESIS) turn else near
    }

    /** [turn] 加减整圈，取离 [other] 最近的那个。 */
    fun near(other: Float, turn: Float): Float = turn + 360f * ((other - turn) / 360f).roundToInt()

    /** 写出来的角度，0–180：[sweep] 比 180° 多出一点时已经在往回减了。 */
    fun shown(sweep: Float): Float = abs(sweep).let { if (it > 180f) 360f - it else it }

    /** 补角：量墙角这样的内角时，手机转过的角度和内角加起来是 180°。 */
    fun supplement(degrees: Float): Float = 180f - degrees

    /** 半角：拼角、切斜口时每一边要切的角度。 */
    fun half(degrees: Float): Float = degrees / 2f

    /** 角度保留一位小数；没有读数时是「—」。 */
    fun format(degrees: Float?): String =
        if (degrees == null || !degrees.isFinite()) NO_READING_TEXT else fixed(abs(degrees), 1)
}
