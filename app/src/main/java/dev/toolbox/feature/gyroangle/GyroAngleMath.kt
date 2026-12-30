package dev.toolbox.feature.gyroangle

import dev.toolbox.core.fixed
import dev.toolbox.core.measure.NO_READING_TEXT
import kotlin.math.abs

/** 转角仪的纯计算和格式化。 */
object GyroAngleMath {

    /** 补角：量墙角这样的内角时，手机转过的角度和内角加起来是 180°。 */
    fun supplement(degrees: Float): Float = 180f - degrees

    /** 半角：拼角、切斜口时每一边要切的角度。 */
    fun half(degrees: Float): Float = degrees / 2f

    /** 角度保留一位小数；没有读数时是「—」。 */
    fun format(degrees: Float?): String =
        if (degrees == null || !degrees.isFinite()) NO_READING_TEXT else fixed(abs(degrees), 1)
}
