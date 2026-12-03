package dev.toolbox.feature.compass

import dev.toolbox.core.measure.AngleMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 指南针自己的小计算：磁干扰判定、磁北 → 真北、读数格式。纯函数。 */
internal object CompassMath {

    /** 地磁场正常范围（μT）。超出说明附近有铁磁性物体或磁铁。 */
    const val FIELD_MIN_MICRO_TESLA = 25f
    const val FIELD_MAX_MICRO_TESLA = 65f

    fun isInterference(fieldMicroTesla: Float): Boolean =
        fieldMicroTesla < FIELD_MIN_MICRO_TESLA || fieldMicroTesla > FIELD_MAX_MICRO_TESLA

    /** 磁北方向角 + 磁偏角（东偏为正）= 真北方向角，归一化到 [0, 360)。 */
    fun trueHeading(magneticHeading: Float, declination: Float): Float =
        AngleMath.normalize(magneticHeading + declination)

    /** 方向角取整到 1°，359.6° 写成 0 而不是 360。 */
    fun roundHeading(heading: Float): Int = AngleMath.normalize(heading).roundToInt() % 360

    /** 「247°」。 */
    fun formatHeading(heading: Float): String = "${roundHeading(heading)}°"

    /** 磁偏角：一位小数，东偏为正、西偏为负，负号用 U+2212；四舍五入后为 0 时不带符号。 */
    fun formatDeclination(declination: Float): String {
        val tenths = (declination * 10f).roundToInt()
        val body = String.format(Locale.ROOT, "%.1f°", abs(tenths) / 10f)
        return when {
            tenths > 0 -> "+$body"
            tenths < 0 -> "−$body"
            else -> body
        }
    }

    /** 磁场强度：一位小数。 */
    fun formatField(microTesla: Float): String = String.format(Locale.ROOT, "%.1f", microTesla)
}
