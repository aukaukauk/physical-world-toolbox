package dev.toolbox.feature.laserdistance

import java.util.Locale
import kotlin.math.tan

/** 激光测距页的纯计算。数组怎么读见 [dev.toolbox.core.catalog.TofValues]。 */
object TofMath {
    /** 光束张角（度），取自同类芯片的公开资料。 */
    const val BEAM_ANGLE_DEG = 25.0

    /** 刻度最右边是多少（mm）。 */
    const val SCALE_MAX_MM = 3000f

    /** 光斑直径（mm）：测的是这一片的距离，不是一个点。 */
    fun spotDiameterMm(distanceMm: Float): Float =
        (2 * distanceMm.coerceAtLeast(0f) * tan(Math.toRadians(BEAM_ANGLE_DEG / 2))).toFloat()

    /** 在 0 到 [SCALE_MAX_MM] 的刻度上的位置，0–1；更远的停在最右边。 */
    fun scalePosition(mm: Float): Float = (mm / SCALE_MAX_MM).coerceIn(0f, 1f)

    /** 不到 1 m 用厘米。按四舍五入后的值判断，免得写出「100.0 cm」。 */
    fun usesCentimeters(mm: Float): Boolean = mm < 999.5f

    /** 1 m 以内写到毫米（「8.4」），以上写到厘米（「2.33」）；负的零点误差写 0。单位见 [usesCentimeters]。 */
    fun format(mm: Float): String {
        val v = mm.coerceAtLeast(0f)
        return if (usesCentimeters(v)) String.format(Locale.ROOT, "%.1f", v / 10) else String.format(Locale.ROOT, "%.2f", v / 1000)
    }
}
