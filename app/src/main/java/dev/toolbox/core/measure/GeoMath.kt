package dev.toolbox.core.measure

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 一个经纬度（度）。 */
internal data class GeoPoint(val latitude: Double, val longitude: Double)

/** 局部平面上的点：以原点为中心，[east] 向东、[north] 向北（米）。 */
internal data class LocalPoint(val east: Double, val north: Double)

/** 经纬度之间的距离和投影（纯函数，有单元测试）。地球按 WGS84 椭球。 */
internal object GeoMath {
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

    /** 两点之间的距离（米）：地心坐标系里的直线距离。几公里以内和沿地面的距离相差不到 1 mm。 */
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
}
