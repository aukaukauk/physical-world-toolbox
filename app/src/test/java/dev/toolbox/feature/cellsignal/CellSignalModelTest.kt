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
import org.junit.Assert.assertNotEquals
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
    fun `keys follow the cell, not its position in the list`() {
        val a = lte(87, 1300, -101)
        val b = lte(302, 100, -106)
        val first = organizeCells(listOf(a, b)).associate { it.pci to it.key }
        // 下一秒系统换了报的顺序、信号也变了：键跟着小区走
        val second = organizeCells(listOf(b.copy(signal = CellSignal(CellRat.LTE, -90)), a)).associate { it.pci to it.key }
        assertEquals(first, second)
        assertTrue(organizeCells(listOf(a, b)).all { it.stable })
    }

    @Test
    fun `cells without channel or pci use the cell id, else fall back to an unstable key`() {
        val withId = CellIdentityInfo(CellRat.GSM, false, cellId = 4711L, signal = CellSignal(CellRat.GSM, -80))
        val anonymous = CellIdentityInfo(CellRat.GSM, false, signal = CellSignal(CellRat.GSM, -85))
        assertEquals("GSM:cid:4711", cellKey(withId))
        assertNull(cellKey(anonymous))
        val rows = organizeCells(listOf(anonymous, withId))
        val byPower = rows.associateBy { it.power }
        assertEquals("GSM:cid:4711", byPower[-80]!!.key)
        assertTrue(byPower[-80]!!.stable)
        // 认不出的按序号：键不重复，但标成不稳定，页面不给它做出现的动画
        assertFalse(byPower[-85]!!.stable)
        // 位置换了也还是同一个键
        assertEquals("GSM:cid:4711", organizeCells(listOf(withId, anonymous)).first { it.power == -80 }.key)
    }

    @Test
    fun `only the cell id rows that clash fall back to position keys`() {
        val one = CellIdentityInfo(CellRat.GSM, false, cellId = 9L, signal = CellSignal(CellRat.GSM, -80))
        val again = CellIdentityInfo(CellRat.GSM, false, cellId = 9L, signal = CellSignal(CellRat.GSM, -90))
        val other = CellIdentityInfo(CellRat.GSM, false, cellId = 10L, signal = CellSignal(CellRat.GSM, -95))
        val rows = organizeCells(listOf(one, again, other))
        // 只有小区编号的不去重（和以前一样），两行都留着
        assertEquals(3, rows.size)
        assertEquals(rows.size, rows.map { it.key }.toSet().size)
        assertEquals(listOf(false, false, true), rows.map { it.stable })
        assertEquals("GSM:cid:10", rows.last().key)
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
        val state = buildCellState(true, reading, dualSim, emptyList())
        assertEquals(CellPageStatus.LIVE, state.status)
        assertEquals(4, state.bars)
        assertEquals(33, state.serving?.pci)
        assertTrue(state.cellsReceived)
        assertEquals(2, state.sims.size)

        val noCells = buildCellState(true, reading, null, emptyList())
        assertFalse(noCells.cellsReceived)
        assertTrue(noCells.locationOn)
        assertNull(noCells.serving)

        val airplane = buildCellState(true, CellularReading(CellState.AIRPLANE, null, null, null, 0), null, emptyList())
        assertEquals(CellPageStatus.AIRPLANE, airplane.status)
        assertNull(airplane.primary)
        assertEquals(0, airplane.bars)

        val locationOff = buildCellState(true, reading, SimCellsSnapshot(emptyList(), locationOn = false, timestampNanos = 1), emptyList())
        assertFalse(locationOff.locationOn)
    }

    @Test
    fun `only the curve changes while the signal holds`() {
        val reading = CellularReading(CellState.IN_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, -92, -10, 12), 1, 10 * sec)
        val points = listOf(SeriesPoint(9_000, -92f), SeriesPoint(10_000, -92f))
        val before = buildCellState(true, reading, dualSim, points.take(1))
        val after = buildCellState(true, reading.copy(timestampNanos = 11 * sec), dualSim, points)
        assertNotEquals(before, after)
        assertEquals(before.withoutCurve(), after.withoutCurve())
        // 主读数、这张卡的小区照旧
        assertEquals(before.shown, after.withoutCurve().shown)
        assertEquals(before.sims, after.withoutCurve().sims)
    }

    @Test
    fun `page shows the data sim until another one is picked`() {
        val reading = CellularReading(CellState.IN_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, -92, -10, 12), 1, 10 * sec)
        val data = buildCellState(true, reading, dualSim, emptyList()).shown
        assertTrue(data.dataSim)
        assertEquals(1, data.index)
        assertEquals(-92, data.signal?.power)
        assertEquals(DataNetwork.ByMode(CellMode.LTE), data.network)

        // 另一张卡：信号从它自己的服务小区来
        val other = buildCellState(true, reading, dualSim, emptyList(), slot = 0).shown
        assertFalse(other.dataSim)
        assertEquals(0, other.index)
        assertEquals(CellPageStatus.LIVE, other.status)
        assertEquals(other.serving?.power, other.signal?.power)
        assertEquals(214, other.serving?.pci)

        // 选的那张拔掉了：回到数据卡；还没有卡的列表时也一样
        assertTrue(buildCellState(true, reading, dualSim, emptyList(), slot = 5).shown.dataSim)
        assertTrue(buildCellState(true, reading, null, emptyList(), slot = 0).shown.dataSim)
    }

    @Test
    fun `other sim without a serving cell says why`() {
        val reading = CellularReading(CellState.IN_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, -92), 1, 10 * sec)
        fun status(cells: List<CellIdentityInfo>?, r: CellularReading = reading): CellPageStatus {
            val sims = dualSim.sims.map { if (it.isDataSim) it else it.copy(cells = cells) }
            return buildCellState(true, r, dualSim.copy(sims = sims), emptyList(), slot = 0).shown.status
        }
        assertEquals(CellPageStatus.NO_SERVICE, status(emptyList()))
        assertEquals(CellPageStatus.WAITING, status(null))
        assertEquals(CellPageStatus.AIRPLANE, status(emptyList(), CellularReading(CellState.AIRPLANE, null, null, null, 0)))
    }

    @Test
    fun `list bars use the chart range`() {
        assertEquals(0f, cellLevel(null), 0f)
        assertEquals(0f, cellLevel(-130), 0f)
        assertEquals(0.5f, cellLevel(-95), 1e-3f)
        assertEquals(1f, cellLevel(-60), 0f)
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
    fun `cell row carries the reported bandwidth`() {
        val row = cellRow(CellIdentityInfo(CellRat.LTE, true, pci = 1, channel = 1300, bandwidthKhz = 15_000), "k")
        assertEquals(15_000, row.bandwidthKhz)
        assertNull(cellRow(CellIdentityInfo(CellRat.NR, true, pci = 1), "k").bandwidthKhz)
    }

    @Test
    fun `carrier count comes from service state then falls back to serving rows`() {
        fun row(role: CellRole) = CellRow(key = "$role", role = role, rat = CellRat.LTE)
        assertEquals(3, carrierCount(listOf(20_000, 20_000, 10_000), emptyList()))
        assertEquals(2, carrierCount(emptyList(), listOf(row(CellRole.SERVING), row(CellRole.SECONDARY), row(CellRole.NEIGHBOR))))
        assertNull(carrierCount(emptyList(), listOf(row(CellRole.NEIGHBOR))))
        assertNull(carrierCount(emptyList(), emptyList()))
    }

    @Test
    fun `numbers use the minus sign`() {
        assertEquals("−97", signed(-97))
        assertEquals("14", signed(14))
    }

    @Test
    fun `a card that has not answered yet keeps its last cells`() {
        fun snapshot(cells: List<CellIdentityInfo>?, subscription: Int = 1, locationOn: Boolean = true) = SimCellsSnapshot(
            listOf(SimCells(0, subscription, null, true, cells, updatedNanos = cells?.let { 1L })),
            locationOn,
            timestampNanos = 2,
        )
        val before = snapshot(listOf(lte(214, 1300, -97, registered = true)))
        val after = snapshot(listOf(lte(87, 1300, -101)))
        assertEquals(before.sims, snapshot(null).keepingCells(before).sims)
        assertEquals(after, after.keepingCells(before))
        assertEquals(null, snapshot(null, subscription = 2).keepingCells(before).sims.single().cells)
        assertEquals(null, snapshot(null, locationOn = false).keepingCells(before).sims.single().cells)
        assertEquals(snapshot(null), snapshot(null).keepingCells(null))
    }
}
