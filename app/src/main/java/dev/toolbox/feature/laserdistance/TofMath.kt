package dev.toolbox.feature.laserdistance

import dev.toolbox.core.fixed
import dev.toolbox.core.measure.DisplayHysteresis
import dev.toolbox.core.source.MOTION_PX_PER_DP
import kotlin.math.abs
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

    /** 刻度有多长（dp），宁可估大。 */
    private const val SCALE_DP = 340f

    /** 两个距离画在刻度上差多少像素。 */
    fun pixelsBetween(a: Float, b: Float): Float = abs(scalePosition(a) - scalePosition(b)) * SCALE_DP * MOTION_PX_PER_DP

    /** 不到 1 m 用厘米。按四舍五入后的值判断，免得写出「100.0 cm」。 */
    fun usesCentimeters(mm: Float): Boolean = mm < 999.5f

    /** 1 m 以内写到毫米（「8.4」），以上写到厘米（「2.33」）；负的零点误差写 0。单位见 [usesCentimeters]。 */
    fun format(mm: Float): String {
        val v = mm.coerceAtLeast(0f)
        return if (usesCentimeters(v)) fixed(v / 10, 1) else fixed(v / 1000, 2)
    }
}

/**
 * 写成数字的距离：最后一位和单位都带回差，手机不动时数字不来回跳。
 *
 * 单位跟着写出来的值走：写着「1.00 m」时，要近到约 99.2 cm 才换回厘米。不然停在 1 m 附近，
 * 差一两毫米就在「99.9 cm」和「1.00 m」之间来回换。
 */
internal class SteadyDistance {
    private val millimeters = DisplayHysteresis(1f)
    private val centimeters = DisplayHysteresis(10f)
    private var inMeters = false

    fun apply(mm: Float): Float {
        if (inMeters || !TofMath.usesCentimeters(mm)) {
            val shown = centimeters.apply(mm)
            inMeters = !TofMath.usesCentimeters(shown)
            if (inMeters) return shown
        }
        return millimeters.apply(mm)
    }
}
