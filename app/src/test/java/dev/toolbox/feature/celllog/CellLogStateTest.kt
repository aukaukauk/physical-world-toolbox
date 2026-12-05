package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.SimCells
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.feature.celllog.CellLogFixtures.LAT0
import dev.toolbox.feature.celllog.CellLogFixtures.LON0
import dev.toolbox.feature.celllog.CellLogFixtures.bookOf
import dev.toolbox.feature.celllog.CellLogFixtures.loggedLte
import dev.toolbox.feature.celllog.CellLogFixtures.lte
import dev.toolbox.feature.celllog.CellLogFixtures.point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class CellLogStateTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val nowMillis = 1_796_454_000_000L
    private val nowNanos = 100_000_000_000L

    private fun sim(cells: List<dev.toolbox.core.source.cellular.CellIdentityInfo>?, ageNanos: Long = 0, data: Boolean = true, slot: Int = 0) =
        SimCells(slot, slot + 1, if (slot == 0) "中国移动" else "中国联通", data, cells, cells?.let { nowNanos - ageNanos })

    private fun snapshot(vararg sims: SimCells) = SimCellsSnapshot(sims.toList(), locationOn = true, timestampNanos = nowNanos)

    private fun fix(ageNanos: Long = 1_000_000_000L, accuracy: Float? = 8f) =
        LocationFix(LAT0, LON0, null, accuracy, "gps", nowMillis, nowNanos - ageNanos)

    private fun build(
        session: CellLogSession = CellLogSession(phase = LoadPhase.READY),
        controls: CellLogControls = CellLogControls(),
        present: Boolean = true,
        permission: Boolean = true,
    ) = CellLogState.build(session, controls, present, permission, nowMillis, nowNanos, zone)

    @Test
    fun `cells older than thirty seconds are not collected`() {
        val fresh = CellLogState.sightings(snapshot(sim(listOf(lte()), ageNanos = 29_000_000_000L)), nowNanos)
        assertEquals(1, fresh.size)
        assertEquals("中国移动", fresh.single().operator)
        val stale = CellLogState.sightings(snapshot(sim(listOf(lte()), ageNanos = 31_000_000_000L)), nowNanos)
        assertTrue(stale.isEmpty())
    }

    @Test
    fun `the now line prefers the data SIM's identified serving cell`() {
        val other = sim(listOf(lte(cellId = 1)), data = false, slot = 0)
        val data = sim(listOf(lte(cellId = null, pci = 1), lte(cellId = 2)), data = true, slot = 1)
        assertEquals(NowLine.Serving("中国联通", CellRat.LTE, "B3", 2L), CellLogState.nowLine(snapshot(other, data), nowNanos))
    }

    @Test
    fun `the now line says waiting, no cell, or falls back to an unidentified serving cell`() {
        assertEquals(NowLine.Waiting, CellLogState.nowLine(null, nowNanos))
        assertEquals(NowLine.Waiting, CellLogState.nowLine(snapshot(sim(null)), nowNanos))
        assertEquals(NowLine.NoCell, CellLogState.nowLine(snapshot(), nowNanos))
        assertEquals(NowLine.NoCell, CellLogState.nowLine(snapshot(sim(emptyList())), nowNanos))
        assertEquals(NowLine.NoCell, CellLogState.nowLine(snapshot(sim(listOf(lte(registered = false)))), nowNanos))
        assertEquals(
            NowLine.Serving("中国移动", CellRat.LTE, "B3", null),
            CellLogState.nowLine(snapshot(sim(listOf(lte(cellId = null)))), nowNanos),
        )
    }

    @Test
    fun `a fix is usable within thirty seconds and two kilometres`() {
        assertTrue(CellLogState.usableFix(fix(), nowNanos) != null)
        assertNull(CellLogState.usableFix(fix(ageNanos = 31_000_000_000L), nowNanos))
        assertNull(CellLogState.usableFix(fix(accuracy = 2_100f), nowNanos))
        assertTrue(CellLogState.usableFix(fix(accuracy = null), nowNanos) != null)
    }

    @Test
    fun `the state counts cells, marks the serving one and limits the rows`() {
        val cells = (1..120).map { loggedLte(cellId = it.toLong(), lastSeen = nowMillis - it * 1_000L, firstSeen = 0L) }
        val serving = loggedLte(cellId = 123_456_789L, lastSeen = nowMillis, firstSeen = nowMillis, points = listOf(point(0.0, -90)))
        val session = CellLogSession(
            phase = LoadPhase.READY,
            book = bookOf(*(cells + serving).toTypedArray()),
            snapshot = snapshot(sim(listOf(lte()))),
            fix = fix(),
            unidentified = setOf("LTE:1:2"),
        )
        val state = build(session)
        assertTrue(state.running)
        assertEquals(121, state.total)
        assertEquals(CellLogUiState.MAX_ROWS, state.rows.size)
        assertEquals(1, state.newToday)
        assertEquals(1, state.located)
        assertEquals(1, state.unidentified)
        val first = state.rows.first()
        assertEquals("LTE|460|00|123456789", first.key)
        assertTrue(first.servingNow)
        assertTrue(first.newToday)
        assertTrue(first.located)
        assertFalse(state.rows[1].located)
        assertTrue(state.hasFix)
        assertTrue(state.map.dots.single().highlight)
        assertTrue(state.now is NowLine.Serving)
    }

    @Test
    fun `nothing runs without permission, while paused, or before the book is read`() {
        val session = CellLogSession(phase = LoadPhase.READY, snapshot = snapshot(sim(listOf(lte()))), fix = fix())
        assertFalse(build(session, permission = false).running)
        assertFalse(build(session, controls = CellLogControls(collecting = false)).running)
        assertFalse(build(session.copy(phase = LoadPhase.LOADING)).running)
        assertFalse(build(session, present = false).running)
        val paused = build(session, controls = CellLogControls(collecting = false))
        assertNull(paused.now)
        assertFalse(paused.hasFix)
    }

    @Test
    fun `nearby falls back to all without a position`() {
        val session = CellLogSession(phase = LoadPhase.READY, book = bookOf(loggedLte(points = listOf(point(0.0, -90)))))
        val state = build(session, controls = CellLogControls(scope = MapScope.NEARBY))
        assertEquals(MapScope.ALL, state.scope)
        assertFalse(state.nearbyAvailable)
    }

    @Test
    fun `the selected cell becomes the detail`() {
        val cell = loggedLte(points = listOf(point(0.0, -90), point(500.0, -95)), lastSeen = nowMillis - 3 * 86_400_000L)
        val state = build(CellLogSession(phase = LoadPhase.READY, book = bookOf(cell)), CellLogControls(selected = cell.key))
        val detail = state.detail!!
        assertEquals(cell, detail.cell)
        assertEquals(SeenText.DaysAgo(3), detail.seen)
        assertEquals(2, detail.map.dots.size)
        assertEquals(1_815.0, detail.frequencyMhz!!, 0.01)
        assertNull(build(CellLogSession(phase = LoadPhase.READY), CellLogControls(selected = "gone")).detail)
    }

    @Test
    fun `storage problems are reported in order`() {
        assertEquals(StorageProblem.TOO_NEW, CellLogUiState(phase = LoadPhase.TOO_NEW, writeFailed = true).storageProblem)
        assertEquals(StorageProblem.UNREADABLE, CellLogUiState(phase = LoadPhase.UNREADABLE).storageProblem)
        assertEquals(StorageProblem.WRITE_FAILED, CellLogUiState(phase = LoadPhase.READY, writeFailed = true).storageProblem)
        assertNull(CellLogUiState(phase = LoadPhase.READY).storageProblem)
        assertFalse(CellLogUiState(phase = LoadPhase.TOO_NEW).canToggle)
    }

    @Test
    fun `an unreadable book can be cleared but one from a newer version cannot`() {
        assertTrue(CellLogUiState(phase = LoadPhase.UNREADABLE).canClear)
        assertFalse(CellLogUiState(phase = LoadPhase.UNREADABLE).canExport)
        assertFalse(CellLogUiState(phase = LoadPhase.TOO_NEW).canClear)
        assertFalse(CellLogUiState(phase = LoadPhase.READY).canClear)
        assertTrue(CellLogUiState(phase = LoadPhase.READY, total = 1).canClear)
    }

    @Test
    fun `an empty list says why it is empty`() {
        assertEquals(EmptyReason.LOADING, CellLogUiState().emptyReason)
        assertEquals(EmptyReason.BLOCKED, CellLogUiState(phase = LoadPhase.TOO_NEW).emptyReason)
        assertEquals(EmptyReason.BLOCKED, CellLogUiState(phase = LoadPhase.UNREADABLE).emptyReason)
        assertEquals(EmptyReason.NOTHING_YET, CellLogUiState(phase = LoadPhase.READY).emptyReason)
    }
}
