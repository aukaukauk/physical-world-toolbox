package dev.toolbox.feature.navmsg

import dev.toolbox.core.source.gnss.Constellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** 星历进度、柱子的顺序、卫星在主图上坐哪。 */
class NavOrbitTest {

    private fun partial(svid: Int, pages: Int, count: Int = 1, constellation: Int = NavTypes.GPS) =
        NavSatRow(constellation, svid, count, NavSatDetail.Partial(pages, ephemerisPages(constellation), trusted = false))

    private fun complete(svid: Int, constellation: Int = NavTypes.GPS) =
        NavSatRow(constellation, svid, 9, NavSatDetail.Ephemeris(26_559_592.0, 0.01, 55.0, healthy = true, trusted = false))

    private fun raw(svid: Int, count: Int = 1) = NavSatRow(NavTypes.BEIDOU, svid, count, NavSatDetail.NotDecoded)

    private fun List<NavSatRow?>.ids() = map { it?.svid }

    @Test
    fun `progress counts pages of one ephemeris`() {
        assertEquals(NavProgress(2, 3), partial(5, 2).progress)
        assertEquals(NavProgress(3, 3), complete(5).progress)
        assertEquals(NavProgress(4, 4), complete(11, NavTypes.GALILEO).progress)
        assertNull(raw(23).progress)
        assertEquals(1f, NavProgress(4, 4).fraction, 0f)
        assertEquals(0f, NavProgress(0, 3).fraction, 0f)
        assertEquals(0f, NavProgress(1, 0).fraction, 0f)
    }

    @Test
    fun `constellations map to the markers of the sky view`() {
        assertEquals(Constellation.GPS, markerOf(NavTypes.GPS))
        assertEquals(Constellation.BEIDOU, markerOf(NavTypes.BEIDOU))
        assertEquals(Constellation.GALILEO, markerOf(NavTypes.GALILEO))
        assertEquals(Constellation.GLONASS, markerOf(NavTypes.GLONASS))
        assertEquals(Constellation.OTHER, markerOf(NavTypes.QZSS))
    }

    @Test
    fun `columns put decoded satellites first and keep the order otherwise`() {
        val rows = listOf(partial(5, 0), raw(1), raw(23), complete(11, NavTypes.GALILEO))
        assertEquals(listOf(5, 11, 1, 23), columnOrder(rows).map { it.svid })
    }

    @Test
    fun `free seats go to the satellites with the most pages`() {
        val slots = OrbitSlots(3)
        assertEquals(listOf(null, null, null), slots.update(emptyList()).ids())
        assertEquals(listOf(7, 9, 5), slots.update(listOf(partial(5, 1), complete(7), partial(9, 1, count = 4), raw(1))).ids())
    }

    @Test
    fun `seated satellites do not move when others arrive or overtake them`() {
        val slots = OrbitSlots(3)
        slots.update(listOf(partial(5, 1)))
        assertEquals(listOf(5, 2, null), slots.update(listOf(complete(2), partial(5, 1))).ids())
        // 位子坐满以后，收得再多也不顶替能解的
        assertEquals(listOf(5, 2, 8), slots.update(listOf(complete(2), partial(5, 1), partial(8, 0))).ids())
        assertEquals(listOf(5, 2, 8), slots.update(listOf(complete(1), complete(2), partial(5, 1), partial(8, 0))).ids())
    }

    @Test
    fun `decoded satellites replace undecoded ones when all seats are taken`() {
        val slots = OrbitSlots(2)
        assertEquals(listOf(23, 24), slots.update(listOf(raw(23, 5), raw(24, 3))).ids())
        assertEquals(listOf(5, 24), slots.update(listOf(partial(5, 0), raw(23, 5), raw(24, 3))).ids())
        // 不能解的不顶替谁
        assertEquals(listOf(5, 24), slots.update(listOf(partial(5, 0), raw(23, 50), raw(24, 3))).ids())
    }

    @Test
    fun `clearing empties the seats`() {
        val slots = OrbitSlots(2)
        slots.update(listOf(partial(5, 0), partial(6, 0)))
        assertEquals(listOf(null, null), slots.update(emptyList()).ids())
        assertEquals(listOf(8, null), slots.update(listOf(partial(8, 0))).ids())
    }

    @Test
    fun `orbit spots do not touch each other`() {
        // 设计图的尺寸：长半轴 138、短半轴 42，卫星连外圈直径约 36
        val at = ORBIT_SPOTS.map { it.offset(138f, 42f) }
        for (i in at.indices) for (j in 0 until i) {
            val gap = hypot(at[i].first - at[j].first, at[i].second - at[j].second)
            assertTrue("$i 和 $j 只隔 $gap", gap > 40f)
        }
        val (x, y) = OrbitSpot(0f, 0f).offset(138f, 42f)
        assertEquals(138f, x, 1e-3f)
        assertEquals(0f, y, 1e-3f)
        assertEquals(42f, OrbitSpot(0f, 0.25f).offset(138f, 42f).second, 1e-3f)
    }
}
