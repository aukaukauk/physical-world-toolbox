package dev.toolbox.feature.compass

import dev.toolbox.core.fixed
import dev.toolbox.core.measure.AngleMath
import dev.toolbox.core.measure.NO_READING_TEXT
import dev.toolbox.core.source.MOTION_PX_PER_DP
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt

/** 指南针自己的小计算：磁干扰判定、磁北 → 真北、读数格式。纯函数。 */
internal object CompassMath {

    /** 地磁场正常范围（μT）。超出说明附近有铁磁性物体或磁铁。 */
    const val FIELD_MIN_MICRO_TESLA = 25f
    const val FIELD_MAX_MICRO_TESLA = 65f

    fun isInterference(fieldMicroTesla: Float): Boolean =
        fieldMicroTesla < FIELD_MIN_MICRO_TESLA || fieldMicroTesla > FIELD_MAX_MICRO_TESLA

    /** 磁干扰提示的回差（μT）：出了正常范围就提示，回到范围以内这么多才收起。 */
    const val INTERFERENCE_HYSTERESIS_MICRO_TESLA = 2f

    /**
     * 磁干扰提示现在该不该显示。[wasShown] 是上一次的判定：没显示时出了 25–65 μT 就显示（同 [isInterference]），
     * 已经显示时要回到 27–63 μT 才收起，磁场强度在边界附近抖动时提示不会一直开合。没有读数（null、NaN）时不显示。
     */
    fun interference(fieldMicroTesla: Float?, wasShown: Boolean): Boolean {
        if (fieldMicroTesla == null || fieldMicroTesla.isNaN()) return false
        if (!wasShown) return isInterference(fieldMicroTesla)
        val margin = INTERFERENCE_HYSTERESIS_MICRO_TESLA
        return fieldMicroTesla < FIELD_MIN_MICRO_TESLA + margin || fieldMicroTesla > FIELD_MAX_MICRO_TESLA - margin
    }

    /** 表盘的半径（dp），宁可估大。 */
    private const val DIAL_RADIUS_DP = 170f

    /** 两个方向角画在表盘上，边缘差多少像素。 */
    fun pixelsBetween(a: Float?, b: Float?): Float {
        if (a == null || b == null) return if (a == b) 0f else Float.POSITIVE_INFINITY
        return abs(AngleMath.difference(a, b)) * (PI.toFloat() / 180f) * DIAL_RADIUS_DP * MOTION_PX_PER_DP
    }

    /** 磁北方向角 + 磁偏角（东偏为正）= 真北方向角，归一化到 [0, 360)。 */
    fun trueHeading(magneticHeading: Float, declination: Float): Float =
        AngleMath.normalize(magneticHeading + declination)

    /** 方向角取整到 1°，359.6° 写成 0 而不是 360。NaN / 无穷大返回 null。 */
    fun roundHeading(heading: Float): Int? =
        if (heading.isFinite()) AngleMath.normalize(heading).roundToInt() % 360 else null

    /**
     * 方向角离正北差多少（度，−180 到 180，往东为正）；指北触感用。|偏差| < [NORTH_ENTER_DEGREES] 时读数显示「0°」。
     * NaN / 无穷大返回 null。
     */
    fun northOffset(heading: Float): Float? {
        if (!heading.isFinite()) return null
        val h = AngleMath.normalize(heading)
        return if (h > 180f) h - 360f else h
    }

    /** 指北触感：进入（读数显示 0°）和离开（偏开 5° 以上才重新上膛）的阈值，一帧转过正北（20° 以内换了正负号）也算。 */
    const val NORTH_ENTER_DEGREES = 0.5f
    const val NORTH_EXIT_DEGREES = 5f
    const val NORTH_CROSS_WINDOW_DEGREES = 20f

    /** 表盘中间的数字，不带「°」：带上以后数字看着偏左。NaN / 无穷大写「—」。 */
    fun formatDial(heading: Float): String = roundHeading(heading)?.toString() ?: NO_READING_TEXT

    /** 「247°」。NaN / 无穷大写「—」。 */
    fun formatHeading(heading: Float): String = roundHeading(heading)?.let { "$it°" } ?: NO_READING_TEXT

    /** 磁偏角：一位小数，东偏为正、西偏为负，负号用 U+2212；四舍五入后为 0 时不带符号。NaN / 无穷大写「—」。 */
    fun formatDeclination(declination: Float): String {
        if (!declination.isFinite()) return NO_READING_TEXT
        val tenths = (declination * 10f).roundToInt()
        val body = "${fixed(abs(tenths) / 10f, 1)}°"
        return when {
            tenths > 0 -> "+$body"
            tenths < 0 -> "−$body"
            else -> body
        }
    }

    /** 磁场强度：一位小数。NaN / 无穷大写「—」。 */
    fun formatField(microTesla: Float): String =
        if (microTesla.isFinite()) fixed(microTesla, 1) else NO_READING_TEXT
}
