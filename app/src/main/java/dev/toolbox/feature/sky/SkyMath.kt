package dev.toolbox.feature.sky

import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.Satellite
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 天空图的纯计算：极坐标落点、图形大小、柱高、排序和计数。不碰 Android，全部有单元测试。
 */
object SkyMath {
    /**
     * 卫星在图上的位置，相对圆心，单位是「地平线圆的半径」：圆心 = 头顶（仰角 90°），
     * 距离 1 = 地平线（仰角 0°），北在上方（y 向下为正，和屏幕坐标一致），东在右。
     * 仰角小于 0 的按 0 处理，落在地平线上。
     *
     * @return (x, y)
     */
    fun polar(azimuthDegrees: Float, elevationDegrees: Float): Pair<Float, Float> {
        val r = (90f - elevationDegrees.coerceIn(0f, 90f)) / 90f
        val a = azimuthDegrees * PI / 180.0
        return Pair((r * sin(a)).toFloat(), (-r * cos(a)).toFloat())
    }

    /** 参考环（仰角）的半径，单位同 [polar]。 */
    fun ringRadius(elevationDegrees: Float): Float = (90f - elevationDegrees) / 90f

    /**
     * 地平线圆的半径（px）：平时是边长 [sidePx] 的 [fraction]；图上沿写着一行高 [labelHeightPx] 的「北」，
     * 离上沿 [topPadPx]，圆的顶端至少还要再往下留 [gapPx]。大字体下字变高，圆跟着缩小，字不压在外圈上。
     */
    fun horizonPx(sidePx: Float, fraction: Float, labelHeightPx: Float, topPadPx: Float, gapPx: Float): Float =
        min(sidePx * fraction, sidePx / 2 - topPadPx - labelHeightPx - gapPx)

    /** 图形直径（dp）：C/N0 12 → 10 dp，48 → 26 dp，超出范围的取端点。和原型一致。 */
    fun markerDiameterDp(cn0DbHz: Float): Float = 10f + (cn0DbHz.coerceIn(12f, 48f) - 12f) / 36f * 16f

    /** 信噪比柱的高度比例：8 dB-Hz → 0，48 → 1（和原型一致），最低 0.05，保证看得见。 */
    fun cn0BarFraction(cn0DbHz: Float): Float = ((cn0DbHz - 8f) / 40f).coerceIn(0.05f, 1f)

    /**
     * 整理一次快照：同一颗星（星座 + 编号）可能在 L1、L5 等多个频点上各出现一次，合并成一颗：
     * C/N0 取最强的，参与定位取「任一频点参与」，位置取有位置的那条。
     * C/N0 ≤ 0（只在历书里、收不到信号）的不算可见，去掉。
     */
    fun visibleSatellites(raw: List<Satellite>): List<Satellite> =
        raw.filter { it.cn0DbHz > 0f }
            .groupBy { it.constellationType to it.svid }
            .values
            .map { signals ->
                val strongest = signals.maxBy { it.cn0DbHz }
                val positioned = signals.firstOrNull { it.hasPosition } ?: strongest
                strongest.copy(
                    usedInFix = signals.any { it.usedInFix },
                    elevationDegrees = positioned.elevationDegrees,
                    azimuthDegrees = positioned.azimuthDegrees,
                    hasPosition = positioned.hasPosition,
                )
            }

    /** 按 C/N0 从高到低。 */
    fun sortedByCn0(satellites: List<Satellite>): List<Satellite> = satellites.sortedByDescending { it.cn0DbHz }

    /**
     * 图例：当前可见的各星座和颗数，按 GPS、北斗、Galileo、GLONASS、其他 的顺序，没有的星座不出现。
     */
    fun constellationCounts(satellites: List<Satellite>): List<Pair<Constellation, Int>> {
        val counts = satellites.groupingBy { it.constellation }.eachCount()
        return Constellation.entries.mapNotNull { c -> counts[c]?.let { c to it } }
    }

    fun usedCount(satellites: List<Satellite>): Int = satellites.count { it.usedInFix }

    /**
     * 定位结果是不是还新鲜：最近一次定位离最近一次卫星快照不超过 [maxAgeNanos]。
     * 信号丢了以后系统不再给定位，旧的水平精度不能一直挂着。
     */
    fun isFixFresh(fixNanos: Long, snapshotNanos: Long, maxAgeNanos: Long = FIX_MAX_AGE_NANOS): Boolean =
        snapshotNanos - fixNanos <= maxAgeNanos

    const val FIX_MAX_AGE_NANOS = 5_000_000_000L
}
