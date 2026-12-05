package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellConnection
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.feature.celllog.CellLogFixtures.bookOf
import dev.toolbox.feature.celllog.CellLogFixtures.gsm
import dev.toolbox.feature.celllog.CellLogFixtures.location
import dev.toolbox.feature.celllog.CellLogFixtures.loggedLte
import dev.toolbox.feature.celllog.CellLogFixtures.lte
import dev.toolbox.feature.celllog.CellLogFixtures.point
import dev.toolbox.ui.haptics.HapticKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CellLogBookTest {

    private fun sighting(cell: CellIdentityInfo, operator: String? = "中国移动") = Sighting(cell, operator)

    // ── 键 ──

    @Test
    fun `an LTE cell with network and cell ids has a key`() {
        assertEquals("LTE|460|00|123456789", cellLogKey(lte()))
    }

    @Test
    fun `the LTE key ignores the tracking area`() {
        assertEquals(cellLogKey(lte(tac = 1)), cellLogKey(lte(tac = 2)))
    }

    @Test
    fun `a cell without a cell id or network code has no key`() {
        assertNull(cellLogKey(lte(cellId = null)))
        assertNull(cellLogKey(lte(mcc = null)))
        assertNull(cellLogKey(lte(mnc = null)))
    }

    @Test
    fun `a GSM cell needs its location area`() {
        assertNull(cellLogKey(gsm(lac = null)))
        assertEquals("GSM|460|00|9876|4321", cellLogKey(gsm()))
    }

    @Test
    fun `CDMA cells are not collected`() {
        val cdma = CellIdentityInfo(CellRat.CDMA, registered = true, cellId = 5, mcc = "460", mnc = "03", areaCode = 1)
        assertNull(cellLogKey(cdma))
    }

    @Test
    fun `lteSite splits the ECI into eNB and sector`() {
        assertEquals(482_253L to 21, lteSite(123_456_789L))
    }

    // ── 收进小区 ──

    @Test
    fun `a new serving cell with a location becomes one entry with one point`() {
        val update = CellLogBook().observe(listOf(sighting(lte())), location(), 1_000L)
        assertEquals(1, update.added)
        assertTrue(update.dirty)
        val cell = update.book.cells.values.single()
        assertEquals(1, cell.points.size)
        assertEquals(1, cell.visits)
        assertEquals(1_000L, cell.firstSeenMillis)
        assertEquals("中国移动", cell.operator)
        assertTrue(cell.served)
        assertEquals("B3", cell.band)
        assertEquals(-97, cell.bestDbm)
    }

    @Test
    fun `seeing the same cell again three seconds later changes nothing`() {
        val first = CellLogBook().observe(listOf(sighting(lte())), location(), 0L).book
        val again = first.observe(listOf(sighting(lte())), location(), 3_000L)
        assertEquals(0, again.added)
        assertFalse(again.dirty)
        assertSame(first, again.book)
    }

    @Test
    fun `coming back after half an hour counts a new visit`() {
        val first = CellLogBook().observe(listOf(sighting(lte())), null, 0L).book
        val back = first.observe(listOf(sighting(lte())), null, 31 * 60_000L)
        assertTrue(back.dirty)
        val cell = back.book.cells.values.single()
        assertEquals(2, cell.visits)
        assertEquals(31 * 60_000L, cell.lastSeenMillis)
    }

    @Test
    fun `last seen only moves in five minute steps`() {
        val first = CellLogBook().observe(listOf(sighting(lte())), null, 0L).book
        val soon = first.observe(listOf(sighting(lte())), null, 4 * 60_000L).book
        assertEquals(0L, soon.cells.values.single().lastSeenMillis)
        val later = first.observe(listOf(sighting(lte())), null, 5 * 60_000L).book
        assertEquals(5 * 60_000L, later.cells.values.single().lastSeenMillis)
        assertEquals(1, later.cells.values.single().visits)
    }

    @Test
    fun `a point 100 m from the last one is not added but 200 m away is`() {
        val first = CellLogBook().observe(listOf(sighting(lte())), location(0.0), 0L).book
        val near = first.observe(listOf(sighting(lte())), location(100.0), 1_000L)
        assertEquals(1, near.book.cells.values.single().points.size)
        val far = first.observe(listOf(sighting(lte())), location(200.0), 1_000L)
        assertTrue(far.dirty)
        assertEquals(2, far.book.cells.values.single().points.size)
    }

    private fun sixPoints(ta: Int? = null) = (0 until 6).map { i -> point(i * 1000.0, -100 + i, ta) }

    @Test
    fun `a seventh point stronger than the weakest replaces it`() {
        val book = bookOf(loggedLte(points = sixPoints()))
        val update = book.observe(listOf(sighting(lte(dbm = -90))), location(10_000.0), 1_000L)
        val points = update.book.cells.values.single().points
        assertEquals(6, points.size)
        assertTrue(points.none { it.dbm == -100 })
        assertTrue(points.any { it.dbm == -90 })
    }

    @Test
    fun `a seventh point weaker than the weakest leaves the points alone`() {
        val book = bookOf(loggedLte(points = sixPoints(), bestDbm = -95))
        val update = book.observe(listOf(sighting(lte(dbm = -110))), location(10_000.0), 1_000L)
        assertEquals(sixPoints(), update.book.cells.values.single().points)
    }

    @Test
    fun `points with timing advance are not replaced by points without`() {
        val points = (0 until 6).map { i -> point(i * 1000.0, -100 + i, ta = if (i == 0) 12 else null) }
        val replaced = CellLogBook.withPoint(points, point(10_000.0, -99, ta = null))
        // 最弱的那个带 TA，换掉的是不带 TA 里最弱的（−99 比 −99 不强，所以不换）
        assertEquals(points, replaced)
        val stronger = CellLogBook.withPoint(points, point(10_000.0, -90, ta = null))
        assertEquals(-100, stronger[0].dbm)
        assertTrue(stronger.none { it.dbm == -99 })
    }

    @Test
    fun `a point with timing advance can replace one without`() {
        val points = sixPoints()
        val replaced = CellLogBook.withPoint(points, point(10_000.0, -90, ta = 5))
        assertEquals(5, replaced.first { it.dbm == -90 }.ta)
    }

    @Test
    fun `a stale location adds no point`() {
        val update = CellLogBook().observe(listOf(sighting(lte())), location(ageMillis = 40_000), 0L)
        assertEquals(1, update.added)
        assertTrue(update.book.cells.values.single().points.isEmpty())
    }

    @Test
    fun `a location coarser than two kilometres adds no point`() {
        val update = CellLogBook().observe(listOf(sighting(lte())), location(accuracy = 2_500f), 0L)
        assertTrue(update.book.cells.values.single().points.isEmpty())
        val ok = CellLogBook().observe(listOf(sighting(lte())), location(accuracy = 1_500f), 0L)
        assertEquals(1, ok.book.cells.values.single().points.size)
    }

    @Test
    fun `a stronger signal without a location raises the best signal but keeps the points`() {
        val first = CellLogBook().observe(listOf(sighting(lte(dbm = -100))), location(), 0L).book
        val update = first.observe(listOf(sighting(lte(dbm = -80))), null, 1_000L)
        assertTrue(update.dirty)
        val cell = update.book.cells.values.single()
        assertEquals(-80, cell.bestDbm)
        assertEquals(listOf(-100), cell.points.map { it.dbm })
    }

    @Test
    fun `a full book takes no new cells`() {
        val cells = (0 until CellLogBook.MAX_CELLS).map { loggedLte(cellId = it.toLong()) }
        val full = bookOf(*cells.toTypedArray())
        val update = full.observe(listOf(sighting(lte(cellId = 999_999L))), null, 0L)
        assertEquals(0, update.added)
        assertFalse(update.dirty)
        assertEquals(CellLogBook.MAX_CELLS, update.book.size)
    }

    @Test
    fun `neighbours without a cell id are not collected but are counted`() {
        val neighbour = lte(cellId = null, registered = false, pci = 88, channel = 1825)
        val update = CellLogBook().observe(listOf(sighting(neighbour)), location(), 0L)
        assertEquals(0, update.book.size)
        assertFalse(update.dirty)
        assertEquals(setOf("LTE:1825:88"), update.unidentified)
    }

    @Test
    fun `serving and secondary cells without a cell id are not counted as unknown neighbours`() {
        val nsaNr = CellIdentityInfo(
            rat = CellRat.NR,
            registered = false,
            pci = 500,
            channel = 627264,
            cellId = null,
            areaCode = null,
            mcc = null,
            mnc = null,
            signal = null,
            connection = CellConnection.SECONDARY,
        )
        val serving = lte(cellId = null, pci = 214, channel = 1300)
        val update = CellLogBook().observe(listOf(sighting(nsaNr), sighting(serving)), location(), 0L)
        assertEquals(0, update.book.size)
        assertTrue(update.unidentified.isEmpty())
    }

    @Test
    fun `a neighbour with a full id does not borrow the SIM's operator name`() {
        val update = CellLogBook().observe(listOf(sighting(lte(registered = false))), null, 0L)
        val cell = update.book.cells.values.single()
        assertNull(cell.operator)
        assertFalse(cell.served)
    }

    @Test
    fun `a cell later seen as serving is marked served and keeps newer details`() {
        val first = CellLogBook().observe(listOf(sighting(lte(registered = false, pci = null))), null, 0L).book
        val update = first.observe(listOf(sighting(lte(registered = true, pci = 300, tac = 1))), null, 1_000L)
        val cell = update.book.cells.values.single()
        assertTrue(cell.served)
        assertEquals(300, cell.pci)
        assertEquals(1, cell.areaCode)
        assertEquals("中国移动", cell.operator)
    }

    @Test
    fun `remove drops one cell`() {
        val book = bookOf(loggedLte(cellId = 1), loggedLte(cellId = 2))
        val left = book.remove("LTE|460|00|1")
        assertEquals(setOf("LTE|460|00|2"), left.cells.keys)
        assertSame(left, left.remove("missing"))
    }

    // ── 统计 ──

    @Test
    fun `sorting by recent and by strongest`() {
        val a = loggedLte(cellId = 1, lastSeen = 10, bestDbm = -100)
        val b = loggedLte(cellId = 2, lastSeen = 30, bestDbm = null)
        val c = loggedLte(cellId = 3, lastSeen = 20, bestDbm = -80)
        val d = loggedLte(cellId = 4, lastSeen = 20, bestDbm = -80)
        assertEquals(listOf(2L, 3L, 4L, 1L), CellLogStats.sorted(listOf(a, b, c, d), CellLogSort.RECENT).map { it.cellId })
        assertEquals(listOf(3L, 4L, 1L, 2L), CellLogStats.sorted(listOf(d, b, a, c), CellLogSort.STRONGEST).map { it.cellId })
    }

    @Test
    fun `new today counts cells first seen since local midnight`() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        // 2026-12-05 15:00 北京时间；当天 0 点是 2026-12-04 16:00 UTC
        val now = 1_796_454_000_000L
        val midnight = CellLogStats.startOfToday(now, zone)
        assertEquals(now - 15 * 3_600_000L, midnight)
        val before = loggedLte(cellId = 1, firstSeen = midnight - 1)
        val after = loggedLte(cellId = 2, firstSeen = midnight)
        assertEquals(1, CellLogStats.newToday(listOf(before, after), now, zone))
    }

    @Test
    fun `LTE sites are counted once per eNB and network`() {
        val cells = listOf(
            loggedLte(cellId = 482_253L * 256 + 1),
            loggedLte(cellId = 482_253L * 256 + 2),
            loggedLte(cellId = 482_254L * 256 + 1),
            loggedLte(cellId = 482_253L * 256 + 1, mnc = "01"),
            loggedLte(cellId = 1, rat = CellRat.NR, band = "n78"),
        )
        assertEquals(3, CellLogStats.lteSites(cells))
        assertEquals(1, CellLogStats.nrCells(cells))
    }

    @Test
    fun `bands are deduplicated and ordered by technology then number`() {
        val cells = listOf(
            loggedLte(cellId = 1, band = "B8"),
            loggedLte(cellId = 2, band = "B3"),
            loggedLte(cellId = 3, band = "n78", rat = CellRat.NR),
            loggedLte(cellId = 4, band = "n41/n78", rat = CellRat.NR),
            loggedLte(cellId = 5, band = "B3"),
            loggedLte(cellId = 6, band = "B1", rat = CellRat.WCDMA),
            loggedLte(cellId = 7, band = null),
        )
        assertEquals(listOf("B3", "B8", "n41", "n78", "WCDMA B1"), CellLogStats.bands(cells))
    }

    @Test
    fun `networks are grouped with the newest operator name`() {
        val cells = listOf(
            loggedLte(cellId = 1, lastSeen = 10, operator = "CMCC"),
            loggedLte(cellId = 2, lastSeen = 20, operator = "中国移动"),
            loggedLte(cellId = 3, lastSeen = 30, operator = null),
            loggedLte(cellId = 4, mnc = "01", operator = null),
        )
        assertEquals(
            listOf(NetworkCount("460-00", "中国移动", 3), NetworkCount("460-01", null, 1)),
            CellLogStats.networks(cells),
        )
    }

    @Test
    fun `discovery haptic only when the session count grows`() {
        assertEquals(HapticKind.CONFIRM, discoveryHaptic(0, 1))
        assertNull(discoveryHaptic(3, 0))
        assertNull(discoveryHaptic(2, 2))
        assertNotNull(discoveryHaptic(2, 5))
    }
}
