package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 距离和投影。参考值：WGS84 椭球上一度纬度、一度经度的长度（公开的经纬度长度表，例如维基百科「Latitude」条目）：
 * 赤道处纬度 1° = 110 574.3 m、经度 1° = 111 319.5 m；北纬 45° 处纬度 1° = 111 131.8 m、经度 1° = 78 847.0 m。
 * 这里取 0.01° 和 0.001° 的小段，曲率的影响可以忽略。
 */
class GeoMathTest {

    @Test
    fun distanceMatchesDegreeLengths() {
        // 赤道
        assertEquals(1105.743, GeoMath.distanceMeters(GeoPoint(-0.005, 30.0), GeoPoint(0.005, 30.0)), 0.01)
        assertEquals(1113.195, GeoMath.distanceMeters(GeoPoint(0.0, 29.995), GeoPoint(0.0, 30.005)), 0.01)
        // 北纬 45°
        assertEquals(1111.318, GeoMath.distanceMeters(GeoPoint(44.995, 10.0), GeoPoint(45.005, 10.0)), 0.01)
        assertEquals(788.470, GeoMath.distanceMeters(GeoPoint(45.0, 9.995), GeoPoint(45.0, 10.005)), 0.01)
    }

    @Test
    fun distanceIsSymmetricAndZeroForSamePoint() {
        val a = GeoPoint(39.9042, 116.4074)
        val b = GeoPoint(39.9050, 116.4090)
        assertEquals(GeoMath.distanceMeters(a, b), GeoMath.distanceMeters(b, a), 1e-9)
        assertEquals(0.0, GeoMath.distanceMeters(a, a), 1e-9)
    }

    @Test
    fun localPlaneAxes() {
        val origin = GeoPoint(45.0, 10.0)
        val north = GeoMath.toLocal(origin, GeoPoint(45.001, 10.0))
        assertEquals(0.0, north.east, 1e-6)
        assertEquals(111.132, north.north, 0.01)
        val east = GeoMath.toLocal(origin, GeoPoint(45.0, 10.001))
        assertEquals(78.847, east.east, 0.01)
        // 切平面上往东走，地面在平面下方弯下去一点点，北向分量只有毫米级
        assertEquals(0.0, east.north, 0.001)
    }
}
