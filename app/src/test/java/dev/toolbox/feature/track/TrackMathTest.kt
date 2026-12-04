package dev.toolbox.feature.track

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 距离和面积。参考值：WGS84 椭球上一度纬度、一度经度的长度（公开的经纬度长度表，例如维基百科「Latitude」条目）：
 * 赤道处纬度 1° = 110 574.3 m、经度 1° = 111 319.5 m；北纬 45° 处纬度 1° = 111 131.8 m、经度 1° = 78 847.0 m。
 * 这里取 0.01° 和 0.001° 的小段，曲率的影响可以忽略。
 */
class TrackMathTest {

    @Test
    fun distanceMatchesDegreeLengths() {
        // 赤道
        assertEquals(1105.743, TrackMath.distanceMeters(GeoPoint(-0.005, 30.0), GeoPoint(0.005, 30.0)), 0.01)
        assertEquals(1113.195, TrackMath.distanceMeters(GeoPoint(0.0, 29.995), GeoPoint(0.0, 30.005)), 0.01)
        // 北纬 45°
        assertEquals(1111.318, TrackMath.distanceMeters(GeoPoint(44.995, 10.0), GeoPoint(45.005, 10.0)), 0.01)
        assertEquals(788.470, TrackMath.distanceMeters(GeoPoint(45.0, 9.995), GeoPoint(45.0, 10.005)), 0.01)
    }

    @Test
    fun distanceIsSymmetricAndZeroForSamePoint() {
        val a = GeoPoint(39.9042, 116.4074)
        val b = GeoPoint(39.9050, 116.4090)
        assertEquals(TrackMath.distanceMeters(a, b), TrackMath.distanceMeters(b, a), 1e-9)
        assertEquals(0.0, TrackMath.distanceMeters(a, a), 1e-9)
    }

    @Test
    fun pathLengthSumsSegments() {
        // 沿经线走 10 段，每段 0.001°：总长等于一次 0.01°
        val points = (0..10).map { GeoPoint(44.995 + it * 0.001, 10.0) }
        assertEquals(1111.318, TrackMath.pathLength(points), 0.01)
        assertEquals(0.0, TrackMath.pathLength(points.take(1)), 0.0)
    }

    @Test
    fun localPlaneAxes() {
        val origin = GeoPoint(45.0, 10.0)
        val north = TrackMath.toLocal(origin, GeoPoint(45.001, 10.0))
        assertEquals(0.0, north.east, 1e-6)
        assertEquals(111.132, north.north, 0.01)
        val east = TrackMath.toLocal(origin, GeoPoint(45.0, 10.001))
        assertEquals(78.847, east.east, 0.01)
        // 切平面上往东走，地面在平面下方弯下去一点点，北向分量只有毫米级
        assertEquals(0.0, east.north, 0.001)
    }

    /** 平面上的已知多边形：矩形、三角形、凹多边形（L 形）、首尾重复、顺逆时针。 */
    @Test
    fun shoelaceOnKnownPolygons() {
        fun poly(vararg xy: Pair<Double, Double>) = xy.map { LocalPoint(it.first, it.second) }
        val rect = poly(0.0 to 0.0, 40.0 to 0.0, 40.0 to 25.0, 0.0 to 25.0)
        assertEquals(1000.0, TrackMath.shoelaceArea(rect), 1e-9)
        assertEquals(1000.0, TrackMath.shoelaceArea(rect.reversed()), 1e-9)
        assertEquals(1000.0, TrackMath.shoelaceArea(rect + rect.first()), 1e-9)
        assertEquals(60.0, TrackMath.shoelaceArea(poly(0.0 to 0.0, 12.0 to 0.0, 0.0 to 10.0)), 1e-9)
        // L 形：10×10 的方块去掉右上 5×5
        val l = poly(0.0 to 0.0, 10.0 to 0.0, 10.0 to 5.0, 5.0 to 5.0, 5.0 to 10.0, 0.0 to 10.0)
        assertEquals(75.0, TrackMath.shoelaceArea(l), 1e-9)
        assertEquals(0.0, TrackMath.shoelaceArea(poly(0.0 to 0.0, 5.0 to 5.0)), 0.0)
    }

    /** 经纬度围成的格子：赤道 0.001° × 0.001° = 110.574 m × 111.319 m。 */
    @Test
    fun areaOfGeographicCells() {
        val cell = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.001), GeoPoint(0.001, 0.001), GeoPoint(0.001, 0.0))
        assertEquals(110.5743 * 111.3195, TrackMath.areaSquareMeters(cell), 1.0)
        // 北纬 45° 的直角三角形：两条直角边 111.132 m（向北）和 78.847 m（向东）
        val triangle = listOf(GeoPoint(45.0, 10.0), GeoPoint(45.001, 10.0), GeoPoint(45.0, 10.001))
        assertEquals(0.5 * 111.132 * 78.847, TrackMath.areaSquareMeters(triangle), 1.0)
    }

    @Test
    fun gridStepsAreRound() {
        assertEquals(20.0, TrackMath.gridStep(100.0), 0.0)
        assertEquals(10.0, TrackMath.gridStep(43.0), 0.0)
        assertEquals(10.0, TrackMath.gridStep(50.0), 0.0)
        assertEquals(2.0, TrackMath.gridStep(7.0), 0.0)
        assertEquals(5000.0, TrackMath.gridStep(12_000.0), 0.0)
        assertEquals(0.5, TrackMath.gridStep(2.2), 1e-12)
    }

    @Test
    fun viewportFitsTheTrack() {
        // 没有点时按最小跨度画，以原点为中心；图比较扁，按高度放下 20 m
        val empty = TrackViewport.fit(emptyList())
        assertEquals(0.0, empty.centerEast, 0.0)
        assertEquals(TrackViewport.MIN_SPAN_M / (TrackViewport.HEIGHT - 2 * TrackViewport.MARGIN), empty.metersPerUnit, 1e-12)
        // 东西 200 m、南北 50 m：按宽度缩放，中心在中点
        val v = TrackViewport.fit(listOf(LocalPoint(0.0, 0.0), LocalPoint(200.0, 50.0)))
        assertEquals(100.0, v.centerEast, 1e-9)
        assertEquals(25.0, v.centerNorth, 1e-9)
        assertEquals(200.0 / (TrackViewport.WIDTH - 2 * TrackViewport.MARGIN), v.metersPerUnit, 1e-12)
        // 图宽约 237 m，分 5 格 → 每格 50 m
        assertEquals(50.0, v.gridStep, 0.0)
    }

    @Test
    fun formatting() {
        assertEquals("—", TrackFormat.distance(null))
        assertEquals("0 m", TrackFormat.distance(0.0))
        assertEquals("356 m", TrackFormat.distance(356.4))
        assertEquals("1.00 km", TrackFormat.distance(999.6))
        assertEquals("1.23 km", TrackFormat.distance(1234.0))
        assertEquals("12.3 km", TrackFormat.distance(12_345.0))
        assertEquals("—", TrackFormat.area(null))
        assertEquals("1,234 m²", TrackFormat.area(1234.4))
        assertEquals("0.12 km²", TrackFormat.area(123_456.0))
        assertEquals("1.9", TrackFormat.mu(1234.0))
        assertEquals("0.02", TrackFormat.mu(12.0))
        assertEquals("00:00", TrackFormat.elapsed(0))
        assertEquals("05:07", TrackFormat.elapsed(307_900))
        assertEquals("1:05:07", TrackFormat.elapsed(3_907_000))
        assertEquals("10 m", TrackFormat.gridStep(10.0))
        assertEquals("2 km", TrackFormat.gridStep(2000.0))
        assertEquals("0.5 m", TrackFormat.gridStep(0.5))
    }
}
