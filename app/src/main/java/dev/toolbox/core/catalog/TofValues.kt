package dev.toolbox.core.catalog

import kotlin.math.abs

/**
 * 机身激光测距传感器（飞行时间）的一条读数。
 *
 * @property distanceMm 到物体的距离（mm）。几乎贴住时会略小于 0，是零点误差。
 * @property sigmaMm 传感器自己估计的误差（mm）。回光越弱越大。
 */
data class TofSample(val distanceMm: Float, val sigmaMm: Float) {
    /** 误差比这个距离上该有的大，就是假读数：扫过边缘、回光太弱时，距离会一下跳开几百毫米。 */
    val reliable: Boolean get() = sigmaMm <= TofValues.allowedSigmaMm(distanceMm)
}

/**
 * 激光测距传感器（[SensorTypes.TOF]）的数组怎么读。纯函数，单元测试覆盖。
 *
 * 厂商没有公开数组的含义，下面是对照实测推断的：第 1 个是距离，第 2 个是状态，第 3、4 个是距离的上下限
 * （距离总是它们的中点），第 6 个是误差估计。状态在实测里一直是 0，测飘了也是 0，所以可不可信看误差。
 */
object TofValues {
    // 可信的误差上限：近处 1.5 mm，每远 1 m 放宽 4 mm，最多 10 mm。实测近处约 0.7 mm、2.3 m 处约 2.4 mm；
    // 对着 2 m 外却报 0.5 m 的那种假读数，误差在 7 mm 以上
    private const val SIGMA_BASE_MM = 1.5f
    private const val SIGMA_PER_MM = 0.004f
    private const val SIGMA_MAX_MM = 10f

    private const val INDEX_DISTANCE = 0
    private const val INDEX_STATUS = 1
    private const val INDEX_LOW = 2
    private const val INDEX_HIGH = 3
    private const val INDEX_SIGMA = 5

    /** 距离和上下限中点最多差这么多（mm），再大说明数组不是推断的那种排列。 */
    private const val LAYOUT_TOLERANCE_MM = 1f

    /** 断这么久以内接着显示上一个可信的读数。实测扫过边缘时最多连着 9 条不可信，约 0.33 秒。 */
    const val HOLD_NANOS = 500_000_000L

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

    /**
     * 能拿来显示的距离（mm）；不可信时为 null。只有一个数的不是传感器的原始数组，
     * 是已经挑出来的距离（平滑后的、列表格子里的），原样返回。
     */
    fun distanceMm(values: FloatArray): Float? =
        if (values.size == 1) values[0].takeIf { it.isFinite() } else parse(values)?.takeIf { it.reliable }?.distanceMm
}

/** 逐条吃读数，给出该显示的距离：断 [TofValues.HOLD_NANOS] 以内接着给上一个可信的，数字不会一闪一闪。 */
class TofHold {
    private var last: Float? = null
    private var lastNanos = 0L

    fun accept(values: FloatArray, nanos: Long): Float? {
        val mm = TofValues.distanceMm(values)
        if (mm != null) {
            last = mm
            lastNanos = nanos
        } else if (nanos - lastNanos > TofValues.HOLD_NANOS) {
            last = null
        }
        return last
    }
}
