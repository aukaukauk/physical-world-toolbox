package dev.toolbox.feature.celllog

import dev.toolbox.core.measure.GeoPoint
import dev.toolbox.feature.celllog.CellLogFixtures.LAT0
import dev.toolbox.feature.celllog.CellLogFixtures.LON0
import dev.toolbox.feature.celllog.CellLogFixtures.north
import dev.toolbox.feature.celllog.CellLogFixtures.point
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CellLogGeoTest {

    private val usableE = CellLogViewport.WIDTH - 2 * CellLogViewport.MARGIN
    private val usableN = CellLogViewport.HEIGHT - 2 * CellLogViewport.MARGIN

    /** 点在图的可用区域里（中心 ± 半宽、半高）。 */
    private fun inView(map: CellLogMap, dot: MapDot): Boolean {
        val v = map.viewport
        val halfE = usableE / 2 * v.metersPerUnit + 1e-6
        val halfN = usableN / 2 * v.metersPerUnit + 1e-6
        return abs(dot.at.east - v.centerEast) <= halfE && abs(dot.at.north - v.centerNorth) <= halfN
    }

    @Test
    fun `two points ten kilometres apart both fit with a 2 or 5 km grid`() {
        val places = listOf("a" to GeoPoint(LAT0, LON0), "b" to GeoPoint(north(10_000.0), LON0))
        val map = CellLogGeo.frame(places, null, MapScope.ALL, emptySet())
        assertEquals(2, map.dots.size)
        assertTrue(map.dots.all { inView(map, it) })
        assertTrue("网格 ${map.viewport.gridStep}", map.viewport.gridStep == 2_000.0 || map.viewport.gridStep == 5_000.0)
    }

    @Test
    fun `a single point is shown over two kilometres`() {
        val map = CellLogGeo.frame(listOf("a" to GeoPoint(LAT0, LON0)), null, MapScope.ALL, emptySet())
        val expected = maxOf(CellLogGeo.MIN_SPAN_M / usableE, CellLogGeo.MIN_SPAN_M / usableN)
        assertEquals(expected, map.viewport.metersPerUnit, 1e-9)
        assertEquals(0.0, map.dots.single().at.east, 1e-6)
    }

    @Test
    fun `nearby leaves out points more than five kilometres away`() {
        val here = GeoPoint(LAT0, LON0)
        val places = listOf("near" to GeoPoint(north(3_000.0), LON0), "far" to GeoPoint(north(6_000.0), LON0))
        val map = CellLogGeo.frame(places, here, MapScope.NEARBY, setOf("near"))
        assertEquals(listOf("near"), map.dots.map { it.key })
        assertTrue(map.dots.single().highlight)
        assertEquals(2, map.located)
        assertEquals(0.0, map.viewport.centerEast, 1e-9)
        assertEquals(0.0, map.viewport.centerNorth, 1e-9)
        assertEquals(0.0, map.here!!.north, 1e-9)
    }

    @Test
    fun `nearby without a current position falls back to everything`() {
        val places = listOf("a" to GeoPoint(LAT0, LON0), "b" to GeoPoint(north(6_000.0), LON0))
        val map = CellLogGeo.frame(places, null, MapScope.NEARBY, emptySet())
        assertEquals(2, map.dots.size)
        assertNull(map.here)
    }

    @Test
    fun `nothing to draw gives the empty map`() {
        assertEquals(CellLogMap.EMPTY, CellLogGeo.frame(emptyList(), null, MapScope.ALL, emptySet()))
    }

    @Test
    fun `the representative point is the strongest one`() {
        val points = listOf(point(0.0, -100, time = 1), point(500.0, -80, time = 2), point(900.0, null, time = 3))
        assertEquals(-80, CellLogGeo.representative(points)!!.dbm)
        assertNull(CellLogGeo.representative(emptyList()))
        // 都没有信号值时取最近的
        val unknown = listOf(point(0.0, null, time = 1), point(500.0, null, time = 5))
        assertEquals(5L, CellLogGeo.representative(unknown)!!.timeMillis)
    }

    @Test
    fun `grid steps are round numbers`() {
        assertEquals(20.0, CellLogGeo.gridStep(100.0, 5), 0.0)
        assertEquals(10.0, CellLogGeo.gridStep(43.0, 5), 0.0)
        assertEquals(10.0, CellLogGeo.gridStep(50.0, 5), 0.0)
        assertEquals(5000.0, CellLogGeo.gridStep(12_000.0, 5), 0.0)
        assertEquals("500 m", CellLogGeo.gridStepText(500.0))
        assertEquals("2 km", CellLogGeo.gridStepText(2000.0))
    }
}
