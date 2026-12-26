package dev.toolbox.feature.track

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** 一个经纬度（度）。 */
internal data class GeoPoint(val latitude: Double, val longitude: Double)

/** 局部平面上的点：以起点为原点，[east] 向东、[north] 向北（米）。 */
internal data class LocalPoint(val east: Double, val north: Double)

/**
 * 轨迹的几何计算（纯函数，有单元测试）。地球按 WGS84 椭球：
 *
 * - 两点距离：两点在地心坐标系里的直线距离。轨迹的相邻两点只隔几米到几十米，弦长和椭球面上的大地线
 *   相差不到十亿分之一，整条轨迹的距离就是各段之和。
 * - 面积：把各点投影到起点处的切平面（局部东北天坐标，只取东、北），在平面上用鞋带公式。
 *   离起点 10 km 以内，投影造成的面积误差小于百万分之一，远小于定位误差带来的影响。
 */
internal object TrackMath {
    private const val A = 6_378_137.0
    private const val F = 1 / 298.257223563
    private const val E2 = F * (2 - F)

    private class Ecef(val x: Double, val y: Double, val z: Double)

    private fun ecef(p: GeoPoint): Ecef {
        val phi = Math.toRadians(p.latitude)
        val lambda = Math.toRadians(p.longitude)
        val n = A / sqrt(1 - E2 * sin(phi) * sin(phi))
        return Ecef(n * cos(phi) * cos(lambda), n * cos(phi) * sin(lambda), n * (1 - E2) * sin(phi))
    }

    /** 两点之间的距离（米）。用于相邻轨迹点（几十米以内）；几公里以内误差也不到 1 mm。 */
    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val p = ecef(a)
        val q = ecef(b)
        val dx = p.x - q.x
        val dy = p.y - q.y
        val dz = p.z - q.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** [p] 在以 [origin] 为原点的切平面上的东、北坐标（米）。 */
    fun toLocal(origin: GeoPoint, p: GeoPoint): LocalPoint {
        val o = ecef(origin)
        val q = ecef(p)
        val dx = q.x - o.x
        val dy = q.y - o.y
        val dz = q.z - o.z
        val phi = Math.toRadians(origin.latitude)
        val lambda = Math.toRadians(origin.longitude)
        val east = -sin(lambda) * dx + cos(lambda) * dy
        val north = -sin(phi) * cos(lambda) * dx - sin(phi) * sin(lambda) * dy + cos(phi) * dz
        return LocalPoint(east, north)
    }

    /** 折线的总长（米）。 */
    fun pathLength(points: List<GeoPoint>): Double =
        points.zipWithNext().sumOf { (a, b) -> distanceMeters(a, b) }

    /**
     * 多边形面积（平方米，取绝对值，和顺时针还是逆时针走无关）：鞋带公式，最后一点自动连回第一点。
     * 首尾重复的点不影响结果。少于 3 个点为 0。
     */
    fun shoelaceArea(points: List<LocalPoint>): Double {
        if (points.size < 3) return 0.0
        var twice = 0.0
        for (i in points.indices) {
            val p = points[i]
            val q = points[(i + 1) % points.size]
            twice += p.east * q.north - q.east * p.north
        }
        return abs(twice) / 2
    }

    /** 经纬度围成的区域面积（平方米）：投影到第一点处的切平面后用鞋带公式。 */
    fun areaSquareMeters(points: List<GeoPoint>): Double {
        if (points.size < 3) return 0.0
        val origin = points.first()
        return shoelaceArea(points.map { toLocal(origin, it) })
    }

    /** 平面上两点的距离（米）。 */
    fun planarDistance(a: LocalPoint, b: LocalPoint): Double = hypot(a.east - b.east, a.north - b.north)

    /**
     * 横放的一行字（半宽 [halfWidth]、半高 [halfHeight]，米）写在 [points] 围成的图形里时的中心：放在图形的重心。
     * 四周都在图形以内才算放得下，放不下为 null。
     */
    fun labelCenter(points: List<LocalPoint>, halfWidth: Double, halfHeight: Double): LocalPoint? {
        val c = centroid(points) ?: return null
        if (!contains(points, c)) return null
        // 中心在里面、又没有边穿过这块矩形，整块就都在里面
        val crossed = points.indices.any { i ->
            touchesBox(points[i], points[(i + 1) % points.size], c, halfWidth, halfHeight)
        }
        return if (crossed) null else c
    }

    /** 多边形的重心；少于 3 个点或面积为 0 时为 null。 */
    private fun centroid(points: List<LocalPoint>): LocalPoint? {
        if (points.size < 3) return null
        var twice = 0.0
        var east = 0.0
        var north = 0.0
        for (i in points.indices) {
            val p = points[i]
            val q = points[(i + 1) % points.size]
            val cross = p.east * q.north - q.east * p.north
            twice += cross
            east += (p.east + q.east) * cross
            north += (p.north + q.north) * cross
        }
        return if (abs(twice) < 1e-9) null else LocalPoint(east / (3 * twice), north / (3 * twice))
    }

    /** [p] 在不在多边形里（向东的射线穿过边的次数是不是奇数）。 */
    private fun contains(points: List<LocalPoint>, p: LocalPoint): Boolean {
        var inside = false
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            if ((a.north > p.north) != (b.north > p.north) &&
                p.east < a.east + (b.east - a.east) * (p.north - a.north) / (b.north - a.north)
            ) {
                inside = !inside
            }
        }
        return inside
    }

    /** 线段 [a]–[b] 有没有碰到以 [c] 为中心的矩形：依次用东西、南北两对边去裁，裁完还剩一截就是碰到了。 */
    private fun touchesBox(a: LocalPoint, b: LocalPoint, c: LocalPoint, halfWidth: Double, halfHeight: Double): Boolean {
        val x = clip(a.east - c.east, b.east - a.east, halfWidth) ?: return false
        val y = clip(a.north - c.north, b.north - a.north, halfHeight) ?: return false
        return maxOf(x.start, y.start, 0.0) <= minOf(x.endInclusive, y.endInclusive, 1.0)
    }

    /** `from + t × delta` 落在 ±[half] 以内的 t 的范围；一直在外面为 null。 */
    private fun clip(from: Double, delta: Double, half: Double): ClosedFloatingPointRange<Double>? {
        if (delta == 0.0) return if (abs(from) <= half) Double.NEGATIVE_INFINITY..Double.POSITIVE_INFINITY else null
        val t = (-half - from) / delta
        val u = (half - from) / delta
        return minOf(t, u)..maxOf(t, u)
    }

    /**
     * 网格间距：把 [spanMeters] 大致分成 [targetCells] 格，取 1、2、5 × 10ⁿ 米里不小于平均格宽的最小值，
     * 这样比例尺上的数字总是整的。
     */
    fun gridStep(spanMeters: Double, targetCells: Int = 5): Double {
        require(spanMeters > 0 && targetCells > 0) { "跨度和格数要大于 0" }
        val raw = spanMeters / targetCells
        val magnitude = 10.0.pow(floor(log10(raw)))
        val step = listOf(1.0, 2.0, 5.0, 10.0).map { it * magnitude }.first { it >= raw * (1 - 1e-9) }
        return step
    }
}

/**
 * 轨迹图的取景：整张图按 [FULL_WIDTH] × [HEIGHT] 个单位设计（实际画时整体缩放），轨迹画在左边 [WIDTH] 宽的一块里，
 * 右边留给比例尺，两者不会叠在一起。轨迹四周留 [MARGIN]，居中、等比例缩放到刚好放下；
 * 跨度不到 [MIN_SPAN_M] 时按这个跨度画，免得几米的抖动被放大成满屏。
 *
 * @property metersPerUnit 一个设计单位代表多少米。
 * @property scaleMeters 比例尺那道横线代表多少米，总是整的。
 */
internal data class TrackViewport(
    val centerEast: Double,
    val centerNorth: Double,
    val metersPerUnit: Double,
    val scaleMeters: Double,
) {
    companion object {
        const val FULL_WIDTH = 340.0
        const val WIDTH = 240.0
        const val HEIGHT = 196.0
        const val MARGIN = 26.0
        const val MIN_SPAN_M = 20.0

        /** 比例尺取轨迹区宽度的约 1/8：横线长 30–75 个单位，右边正好放得下。 */
        private const val SCALE_CELLS = 8

        fun fit(points: List<LocalPoint>): TrackViewport {
            val minE = points.minOfOrNull { it.east } ?: 0.0
            val maxE = points.maxOfOrNull { it.east } ?: 0.0
            val minN = points.minOfOrNull { it.north } ?: 0.0
            val maxN = points.maxOfOrNull { it.north } ?: 0.0
            val spanE = maxOf(maxE - minE, MIN_SPAN_M)
            val spanN = maxOf(maxN - minN, MIN_SPAN_M)
            val metersPerUnit = maxOf(spanE / (WIDTH - 2 * MARGIN), spanN / (HEIGHT - 2 * MARGIN))
            return TrackViewport(
                centerEast = (minE + maxE) / 2,
                centerNorth = (minN + maxN) / 2,
                metersPerUnit = metersPerUnit,
                scaleMeters = TrackMath.gridStep(WIDTH * metersPerUnit, SCALE_CELLS),
            )
        }
    }
}
