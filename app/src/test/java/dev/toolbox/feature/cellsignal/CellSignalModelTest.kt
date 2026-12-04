package dev.toolbox.feature.cellsignal

import dev.toolbox.core.source.cellular.CellConnection
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.cellular.SimCells
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CellSignalModelTest {

    private val sec = 1_000_000_000L

    private fun lte(pci: Int?, channel: Int?, rsrp: Int?, registered: Boolean = false, connection: CellConnection? = null) =
        CellIdentityInfo(
            CellRat.LTE, registered, pci = pci, channel = channel,
            signal = rsrp?.let { CellSignal(CellRat.LTE, it, -11, 10) }, connection = connection,
        )

    // ── 信号格 ──

    @Test
    fun `signal bars follow per rat thresholds`() {
        fun bars(rat: CellRat, p: Int?) = signalBars(CellSignal(rat, p))
        assertEquals(5, bars(CellRat.LTE, -80))
        assertEquals(4, bars(CellRat.LTE, -85)) // 不高于 −85 就不是 5 格
        assertEquals(4, bars(CellRat.LTE, -90))
        assertEquals(3, bars(CellRat.LTE, -100))
        assertEquals(2, bars(CellRat.LTE, -110))
        assertEquals(1, bars(CellRat.LTE, -120))
        assertEquals(5, bars(CellRat.NR, -79))
        assertEquals(4, bars(CellRat.NR, -85))
        assertEquals(5, bars(CellRat.GSM, -80))
        assertEquals(1, bars(CellRat.GSM, -110))
        assertEquals(3, bars(CellRat.CDMA, -90))
        assertEquals(0, bars(CellRat.LTE, null))
        assertEquals(0, signalBars(null))
    }

    @Test
    fun `quality words from bars`() {
        assertEquals(CellQuality.STRONG, cellQuality(5))
        assertEquals(CellQuality.STRONG, cellQuality(4))
        assertEquals(CellQuality.MEDIUM, cellQuality(3))
        assertEquals(CellQuality.WEAK, cellQuality(2))
        assertEquals(CellQuality.WEAK, cellQuality(1))
        assertNull(cellQuality(0))
    }

    @Test
    fun `page status from presence and state`() {
        assertEquals(CellPageStatus.ABSENT, cellPageStatus(false, CellState.IN_SERVICE))
        assertEquals(CellPageStatus.WAITING, cellPageStatus(true, null))
        assertEquals(CellPageStatus.AIRPLANE, cellPageStatus(true, CellState.AIRPLANE))
        assertEquals(CellPageStatus.NO_SIM, cellPageStatus(true, CellState.NO_SIM))
        assertEquals(CellPageStatus.NO_SERVICE, cellPageStatus(true, CellState.NO_SERVICE))
        assertEquals(CellPageStatus.LIVE, cellPageStatus(true, CellState.IN_SERVICE))
    }

    // ── 小区整理 ──

    @Test
    fun `roles come from connection status, falling back to registration`() {
        assertEquals(CellRole.SERVING, roleOf(lte(1, 1300, -90, registered = true)))
        assertEquals(CellRole.SERVING, roleOf(lte(1, 1300, -90, connection = CellConnection.PRIMARY)))
        assertEquals(CellRole.SECONDARY, roleOf(lte(1, 1300, -90, registered = true, connection = CellConnection.SECONDARY)))
        assertEquals(CellRole.NEIGHBOR, roleOf(lte(1, 1300, -90)))
        assertEquals(CellRole.NEIGHBOR, roleOf(lte(1, 1300, -90, connection = CellConnection.NONE)))
    }

    @Test
    fun `cells are deduplicated and sorted serving first then by signal`() {
        val rows = organizeCells(
            listOf(
                lte(87, 1300, -101),
                lte(214, 1300, -97, registered = true),
                lte(302, 100, -106),
                // 同一个邻区报了两次，留强的
                lte(87, 1300, -99),
                lte(15, 1300, null),
                lte(500, 3590, -95, connection = CellConnection.SECONDARY),
                // 信道号和 PCI 都没有：不去重
                lte(null, null, -110),
                lte(null, null, -111),
            ),
        )
        assertEquals(listOf(214, 500, 87, 302, null, null, 15), rows.map { it.pci })
        assertEquals(listOf(CellRole.SERVING, CellRole.SECONDARY), rows.take(2).map { it.role })
        assertEquals(-99, rows[2].power)
        assertEquals(rows.size, rows.map { it.key }.toSet().size)
    }

    @Test
    fun `a duplicate keeps the more important role`() {
        val rows = organizeCells(listOf(lte(214, 1300, -80), lte(214, 1300, -97, registered = true)))
        assertEquals(1, rows.size)
        assertEquals(CellRole.SERVING, rows.single().role)
        assertEquals(-97, rows.single().power)
    }

    @Test
    fun `rows carry band, frequency, ids and plmn`() {
        val row = cellRow(
            CellIdentityInfo(
                CellRat.LTE, true, pci = 214, channel = 1300, cellId = 123L, areaCode = 21_514, mcc = "460", mnc = "00",
                signal = CellSignal(CellRat.LTE, -97, -11, 14),
            ),
            "k",
        )
        assertEquals("B3", row.band)
        assertEquals(1815.0, row.frequencyMhz!!, 1e-6)
        assertEquals(123L, row.cellId)
        assertEquals(21_514, row.areaCode)
        assertEquals("460-00", row.plmn)
        assertEquals(-11, row.quality)
        assertEquals(14, row.sinr)
        assertNull(cellRow(CellIdentityInfo(CellRat.LTE, false, mcc = "460"), "k").plmn)
    }

    // ── 每张卡 ──

    private val dualSim = SimCellsSnapshot(
        sims = listOf(
            SimCells(0, 1, "中国移动", isDataSim = false, cells = listOf(lte(214, 1300, -97, registered = true), lte(87, 1300, -101)), updatedNanos = 1),
            SimCells(
                1, 2, "中国联通", isDataSim = true,
                cells = listOf(
                    CellIdentityInfo(CellRat.NR, true, pci = 501, channel = 633_984, signal = CellSignal(CellRat.NR, -88)),
                    lte(33, 1650, -92, registered = true),
                ),
                updatedNanos = 1,
            ),
        ),
        locationOn = true,
        timestampNanos = 10 * sec,
    )

    @Test
    fun `sim sections count serving and neighbour cells`() {
        val sections = dualSim.sims.map(::simSection)
        assertEquals(listOf(1, 2), sections.map { it.servingCount })
        assertEquals(listOf(1, 0), sections.map { it.neighborCount })
        assertTrue(sections.all { it.received })
        val waiting = simSection(SimCells(0, 1, null, false, cells = null, updatedNanos = null))
        assertFalse(waiting.received)
        assertTrue(waiting.rows.isEmpty())
    }

    @Test
    fun `serving row comes from the data sim with the primary reading's rat`() {
        val sections = dualSim.sims.map(::simSection)
        assertEquals(33, servingRow(sections, CellRat.LTE)?.pci)
        assertEquals(501, servingRow(sections, CellRat.NR)?.pci)
        // 没有同制式的：数据卡的第一个服务小区
        assertEquals(sections[1].rows.first { it.role == CellRole.SERVING }.pci, servingRow(sections, CellRat.GSM)?.pci)
        // 没标数据卡：第一张卡
        val noData = sections.map { it.copy(dataSim = false) }
        assertEquals(214, servingRow(noData, CellRat.LTE)?.pci)
        assertNull(servingRow(emptyList(), CellRat.LTE))
    }

    @Test
    fun `state ties reading, cells and history together`() {
        val reading = CellularReading(CellState.IN_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, -92, -10, 12), 1, 10 * sec)
        val state = buildCellState(true, reading, dualSim, emptyList(), recordHint = false)
        assertEquals(CellPageStatus.LIVE, state.status)
        assertEquals(4, state.bars)
        assertEquals(CellQuality.STRONG, state.quality)
        assertEquals(33, state.serving?.pci)
        assertTrue(state.cellsReceived)
        assertEquals(2, state.sims.size)

        val noCells = buildCellState(true, reading, null, emptyList(), recordHint = true)
        assertFalse(noCells.cellsReceived)
        assertTrue(noCells.locationOn)
        assertNull(noCells.serving)
        assertTrue(noCells.recordHint)

        val airplane = buildCellState(true, CellularReading(CellState.AIRPLANE, null, null, null, 0), null, emptyList(), false)
        assertEquals(CellPageStatus.AIRPLANE, airplane.status)
        assertNull(airplane.primary)
        assertEquals(0, airplane.bars)

        val locationOff = buildCellState(true, reading, SimCellsSnapshot(emptyList(), locationOn = false, timestampNanos = 1), emptyList(), false)
        assertFalse(locationOff.locationOn)
    }

    // ── 曲线 ──

    @Test
    fun `series keeps a minute, collapses gaps and drops leading gaps`() {
        val s = SignalSeries()
        s.add(0, null)
        assertTrue(s.points().isEmpty())
        s.add(1 * sec, -90f)
        s.add(2 * sec, null)
        s.add(3 * sec, null)
        s.add(4 * sec, -95f)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), s.points().map { it.timeMillis })
        assertTrue(s.points()[1].value.isNaN())
        // 一分钟之后最早的点出窗
        s.add(62 * sec, -96f)
        assertEquals(listOf(4_000L, 62_000L), s.points().map { it.timeMillis })
        // 时间倒退：重新开始
        s.add(5 * sec, -80f)
        assertEquals(listOf(5_000L), s.points().map { it.timeMillis })
        s.clear()
        assertTrue(s.points().isEmpty())
    }

    @Test
    fun `series with only gaps has no points`() {
        val s = SignalSeries()
        s.add(1 * sec, -90f)
        s.add(70 * sec, null)
        assertTrue(s.points().isEmpty())
    }

    @Test
    fun `chart span widens in 5 dB steps beyond the base`() {
        assertEquals(BASE_SPAN, chartSpan(emptyList()))
        assertEquals(BASE_SPAN, chartSpan(listOf(SeriesPoint(0, -97f), SeriesPoint(1, Float.NaN))))
        assertEquals(Span(-125f, -70f), chartSpan(listOf(SeriesPoint(0, -121f))))
        assertEquals(Span(-120f, -65f), chartSpan(listOf(SeriesPoint(0, -66f))))
    }

    @Test
    fun `numbers use the minus sign`() {
        assertEquals("−97", signed(-97))
        assertEquals("14", signed(14))
    }
}
