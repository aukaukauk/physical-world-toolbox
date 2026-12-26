package dev.toolbox.feature.sky

import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.Satellite
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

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

    /** 天空的圆盘在图里的位置：圆心的 y 和半径，单位像素。 */
    data class Dome(val centerY: Float, val radius: Float)

    /**
     * 天空的圆盘：半径平时是边长 [sidePx] 的 [DOME_FRACTION]，尽量居中；上面要给「北」让出 [topPx]，下面至少留 [bottomPx]。
     * 大字体下「北」变高，圆先往下挪，挪不动了再缩小。
     */
    fun dome(sidePx: Float, topPx: Float, bottomPx: Float): Dome {
        val radius = min(sidePx * DOME_FRACTION, (sidePx - topPx - bottomPx) / 2)
        return Dome(max(sidePx / 2, topPx + radius), radius)
    }

    private const val DOME_FRACTION = 0.425f

    /**
     * 从（[latitude], [longitude]）看过去方位 [azimuthDegrees]、仰角 [elevationDegrees] 的一颗卫星，落在半径 [shell] 的球壳上的哪一点。
     * 地球半径是 1；坐标和 [dev.toolbox.feature.gps.GlobeView] 一样，z 朝北极。写进 [out] 的三个数里。仰角小于 0 的按 0。
     */
    fun onShell(latitude: Double, longitude: Double, azimuthDegrees: Float, elevationDegrees: Float, shell: Float, out: FloatArray) {
        val lat = Math.toRadians(latitude)
        val lon = Math.toRadians(longitude)
        val az = Math.toRadians(azimuthDegrees.toDouble())
        val el = Math.toRadians(elevationDegrees.coerceIn(0f, 90f).toDouble())
        val east = cos(el) * sin(az)
        val north = cos(el) * cos(az)
        val up = sin(el)
        // 沿视线走多远碰到球壳
        val t = sqrt(up * up + shell * shell - 1.0) - up
        // 先在过所在地的子午面里合成「向外」和「向北」，再加上向东的
        val outward = 1 + t * up
        val axis = outward * cos(lat) - t * north * sin(lat)
        out[0] = (axis * cos(lon) - t * east * sin(lon)).toFloat()
        out[1] = (axis * sin(lon) + t * east * cos(lon)).toFloat()
        out[2] = (outward * sin(lat) + t * north * cos(lat)).toFloat()
    }

    /** 图形直径（dp）：C/N0 12 → 10 dp，48 → 26 dp，超出范围的取端点。和原型一致。 */
    fun markerDiameterDp(cn0DbHz: Float): Float = 10f + (cn0DbHz.coerceIn(12f, 48f) - 12f) / 36f * 16f

    /** 粗柱的高度比例：24 dB-Hz 及以下 → 0.6，48 → 1。最矮也放得下柱里的数字和图形。 */
    fun columnFraction(cn0DbHz: Float): Float = 0.6f + 0.4f * ((cn0DbHz - 24f) / 24f).coerceIn(0f, 1f)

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

    /** 按星座分组，每组从强到弱。没有的星座不出现。 */
    fun byConstellation(satellites: List<Satellite>): Map<Constellation, List<Satellite>> =
        sortedByCn0(satellites).groupBy { it.constellation }

    fun usedCount(satellites: List<Satellite>): Int = satellites.count { it.usedInFix }

    /**
     * 定位结果是不是还新鲜：最近一次定位离最近一次卫星快照不超过 [maxAgeNanos]。
     * 信号丢了以后系统不再给定位，旧的水平精度不能一直挂着。
     */
    fun isFixFresh(fixNanos: Long, snapshotNanos: Long, maxAgeNanos: Long = FIX_MAX_AGE_NANOS): Boolean =
        snapshotNanos - fixNanos <= maxAgeNanos

    const val FIX_MAX_AGE_NANOS = 5_000_000_000L
}
