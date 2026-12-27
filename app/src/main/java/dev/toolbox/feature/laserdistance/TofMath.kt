package dev.toolbox.feature.laserdistance

import java.util.Locale
import kotlin.math.abs
import kotlin.math.tan

/**
 * 机身激光测距传感器（飞行时间）的一条读数。
 *
 * @property distanceMm 到物体的距离（mm）。几乎贴住时会略小于 0，是零点误差。
 * @property sigmaMm 传感器自己估计的误差（mm）。回光越弱越大。
 */
data class TofSample(val distanceMm: Float, val sigmaMm: Float) {
    /** 误差比这个距离上该有的大，就是假读数：扫过边缘、回光太弱时，距离会一下跳开几百毫米。 */
    val reliable: Boolean get() = sigmaMm <= TofMath.allowedSigmaMm(distanceMm)
}

/**
 * 激光测距的纯计算。
 *
 * 厂商没有公开数组的含义，下面是对照实测推断的：第 1 个是距离，第 2 个是状态，第 3、4 个是距离的上下限
 * （距离总是它们的中点），第 6 个是误差估计。状态在实测里一直是 0，测飘了也是 0，所以可不可信看误差。
 */
object TofMath {
    // 可信的误差上限：近处 1.5 mm，每远 1 m 放宽 4 mm，最多 10 mm。实测近处约 0.7 mm、2.3 m 处约 2.4 mm；
    // 对着 2 m 外却报 0.5 m 的那种假读数，误差在 7 mm 以上
    private const val SIGMA_BASE_MM = 1.5f
    private const val SIGMA_PER_MM = 0.004f
    private const val SIGMA_MAX_MM = 10f

    /** 光束张角（度），取自同类芯片的公开资料。 */
    const val BEAM_ANGLE_DEG = 25.0

    /** 刻度最右边是多少（mm）。 */
    const val SCALE_MAX_MM = 3000f

    private const val INDEX_DISTANCE = 0
    private const val INDEX_STATUS = 1
    private const val INDEX_LOW = 2
    private const val INDEX_HIGH = 3
    private const val INDEX_SIGMA = 5

    /** 距离和上下限中点最多差这么多（mm），再大说明数组不是推断的那种排列。 */
    private const val LAYOUT_TOLERANCE_MM = 1f

    /** 解析原始数组。长度不够、状态不是 0、排列对不上时为 null。 */
    fun parse(values: FloatArray): TofSample? {
        if (values.size <= INDEX_SIGMA) return null
        val distance = values[INDEX_DISTANCE]
        val sigma = values[INDEX_SIGMA]
        if (!distance.isFinite() || !sigma.isFinite() || sigma <= 0f) return null
        if (values[INDEX_STATUS] != 0f) return null
        val middle = (values[INDEX_LOW] + values[INDEX_HIGH]) / 2
        // 上下限是 NaN 时比较结果为 false，一样算对不上
        if (!(abs(distance - middle) <= LAYOUT_TOLERANCE_MM)) return null
        return TofSample(distance, sigma)
    }

    fun allowedSigmaMm(distanceMm: Float): Float =
        (SIGMA_BASE_MM + SIGMA_PER_MM * distanceMm.coerceAtLeast(0f)).coerceAtMost(SIGMA_MAX_MM)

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
