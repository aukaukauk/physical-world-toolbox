package dev.toolbox.feature.datasource.radio

import dev.toolbox.R
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellInfoSnapshot
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.feature.datasource.InfoValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CellularDetailModelTest {

    private val lte = CellularReading(
        CellState.IN_SERVICE,
        CellMode.LTE,
        CellSignal(CellRat.LTE, power = -97, quality = -11, sinr = 14),
        slotIndex = 0,
        timestampNanos = 0L,
    )

    private val cells = CellInfoSnapshot(
        listOf(
            CellIdentityInfo(CellRat.LTE, true, listOf(3), pci = 214, channel = 1650, bandwidthKhz = 20_000),
            CellIdentityInfo(CellRat.LTE, false, pci = 87),
            CellIdentityInfo(CellRat.LTE, false, pci = 301),
            CellIdentityInfo(CellRat.LTE, false, pci = 12),
        ),
        0L,
    )

    private fun fields(reading: CellularReading?, snapshot: CellInfoSnapshot?) =
        cellularFields(reading, snapshot).associate { it.label to it.value }

    // ── 页面状态 ──

    @Test
    fun `status from presence and cell state`() {
        assertEquals(CellularStatus.ABSENT, cellularStatus(false, CellState.IN_SERVICE))
        assertEquals(CellularStatus.AIRPLANE, cellularStatus(true, CellState.AIRPLANE))
        assertEquals(CellularStatus.NO_SIM, cellularStatus(true, CellState.NO_SIM))
        assertEquals(CellularStatus.NO_SERVICE, cellularStatus(true, CellState.NO_SERVICE))
        assertEquals(CellularStatus.LIVE, cellularStatus(true, CellState.IN_SERVICE))
        // 刚进页面还不知道：照常画版式
        assertEquals(CellularStatus.LIVE, cellularStatus(true, null))
    }

    // ── 主读数 ──

    @Test
    fun `hero label follows the RAT`() {
        assertEquals(R.string.datasource_cell_rsrp, powerLabel(CellRat.LTE))
        assertEquals(R.string.datasource_cell_rsrp, powerLabel(CellRat.NR))
        assertEquals(R.string.datasource_cell_rsrp, powerLabel(null))
        assertEquals(R.string.datasource_cell_rscp, powerLabel(CellRat.WCDMA))
        assertEquals(R.string.datasource_cell_rscp, powerLabel(CellRat.TDSCDMA))
        assertEquals(R.string.datasource_cell_rssi, powerLabel(CellRat.GSM))
        assertEquals(R.string.datasource_cell_rssi, powerLabel(CellRat.CDMA))
        assertEquals("−97", cellularHero(lte))
        assertNull(cellularHero(lte.copy(primary = null)))
        assertNull(cellularHero(null))
    }

    // ── 键值格 ──

    @Test
    fun `LTE with permission fills the design grid`() {
        val list = cellularFields(lte, cells)
        assertEquals(
            listOf(
                R.string.datasource_cell_mode,
                R.string.datasource_cell_rsrq,
                R.string.datasource_cell_sinr,
                R.string.datasource_cell_band,
                R.string.datasource_cell_pci,
                R.string.datasource_cell_earfcn,
                R.string.datasource_cell_bandwidth,
                R.string.datasource_cell_neighbors,
                R.string.datasource_cell_slot,
            ),
            list.map { it.label },
        )
        assertEquals(
            listOf(
                InfoValue.Res(R.string.datasource_cell_mode_lte),
                InfoValue.Quantity("−11", R.string.datasource_cell_db),
                InfoValue.Quantity("14", R.string.datasource_cell_db),
                InfoValue.Text("B3"),
                InfoValue.Text("214"),
                InfoValue.Text("1650"),
                InfoValue.Quantity("20", R.string.datasource_cell_mhz),
                InfoValue.Count(R.string.datasource_cell_neighbor_count, 3),
                InfoValue.Count(R.string.datasource_cell_slot_value, 1),
            ),
            list.map { it.value },
        )
    }

    @Test
    fun `without permission identity fields are dashes, signal fields stay`() {
        val f = fields(lte, null)
        listOf(
            R.string.datasource_cell_band,
            R.string.datasource_cell_pci,
            R.string.datasource_cell_earfcn,
            R.string.datasource_cell_bandwidth,
            R.string.datasource_cell_neighbors,
        ).forEach { assertEquals(InfoValue.Missing, f[it]) }
        assertEquals(InfoValue.Res(R.string.datasource_cell_mode_lte), f[R.string.datasource_cell_mode])
        assertEquals(InfoValue.Quantity("−11", R.string.datasource_cell_db), f[R.string.datasource_cell_rsrq])
        assertEquals(InfoValue.Count(R.string.datasource_cell_slot_value, 1), f[R.string.datasource_cell_slot])
    }

    @Test
    fun `before the first reading everything is a dash in the design layout`() {
        val list = cellularFields(null, null)
        assertEquals(9, list.size)
        assertTrue(list.all { it.value == InfoValue.Missing })
    }

    @Test
    fun `NSA shows the LTE anchor identity`() {
        val nsa = lte.copy(mode = CellMode.NR_NSA)
        val snapshot = CellInfoSnapshot(
            listOf(
                CellIdentityInfo(CellRat.NR, true, listOf(78), pci = 500, channel = 636_666),
                CellIdentityInfo(CellRat.LTE, true, listOf(3), pci = 214, channel = 1650, bandwidthKhz = 20_000),
            ),
            0L,
        )
        val f = fields(nsa, snapshot)
        assertEquals(InfoValue.Res(R.string.datasource_cell_mode_nr_nsa), f[R.string.datasource_cell_mode])
        assertEquals(InfoValue.Text("B3"), f[R.string.datasource_cell_band])
        assertEquals(InfoValue.Text("214"), f[R.string.datasource_cell_pci])
        assertEquals(InfoValue.Count(R.string.datasource_cell_neighbor_count, 0), f[R.string.datasource_cell_neighbors])
    }

    @Test
    fun `NR SA uses NR-ARFCN and has no bandwidth`() {
        val sa = CellularReading(CellState.IN_SERVICE, CellMode.NR_SA, CellSignal(CellRat.NR, -88, -10, 20), 1, 0L)
        val snapshot = CellInfoSnapshot(listOf(CellIdentityInfo(CellRat.NR, true, listOf(78), pci = 500, channel = 636_666)), 0L)
        val list = cellularFields(sa, snapshot)
        val f = list.associate { it.label to it.value }
        assertEquals(InfoValue.Text("n78"), f[R.string.datasource_cell_band])
        assertEquals(InfoValue.Text("636666"), f[R.string.datasource_cell_nrarfcn])
        assertNull(f[R.string.datasource_cell_earfcn])
        assertNull(f[R.string.datasource_cell_bandwidth])
        assertEquals(InfoValue.Count(R.string.datasource_cell_slot_value, 2), f[R.string.datasource_cell_slot])
    }

    @Test
    fun `WCDMA and GSM list only what they have`() {
        val wcdma = CellularReading(CellState.IN_SERVICE, CellMode.WCDMA, CellSignal(CellRat.WCDMA, -85, -8), 0, 0L)
        val wcdmaCells = CellInfoSnapshot(listOf(CellIdentityInfo(CellRat.WCDMA, true, pci = 301, channel = 10_713)), 0L)
        assertEquals(
            listOf(
                R.string.datasource_cell_mode,
                R.string.datasource_cell_ecno,
                R.string.datasource_cell_psc,
                R.string.datasource_cell_uarfcn,
                R.string.datasource_cell_neighbors,
                R.string.datasource_cell_slot,
            ),
            cellularFields(wcdma, wcdmaCells).map { it.label },
        )
        assertEquals(InfoValue.Quantity("−8", R.string.datasource_cell_db), fields(wcdma, wcdmaCells)[R.string.datasource_cell_ecno])
        assertEquals(InfoValue.Text("301"), fields(wcdma, wcdmaCells)[R.string.datasource_cell_psc])

        val gsm = CellularReading(CellState.IN_SERVICE, CellMode.GSM, CellSignal(CellRat.GSM, -75), 0, 0L)
        assertEquals(
            listOf(
                R.string.datasource_cell_mode,
                R.string.datasource_cell_bsic,
                R.string.datasource_cell_arfcn,
                R.string.datasource_cell_neighbors,
                R.string.datasource_cell_slot,
            ),
            cellularFields(gsm, null).map { it.label },
        )
        val cdma = CellularReading(CellState.IN_SERVICE, CellMode.CDMA, CellSignal(CellRat.CDMA, -80), 0, 0L)
        assertEquals(
            listOf(R.string.datasource_cell_mode, R.string.datasource_cell_neighbors, R.string.datasource_cell_slot),
            cellularFields(cdma, null).map { it.label },
        )
    }

    @Test
    fun `identity of another RAT is not mixed in during a handover`() {
        val lteCells = cells
        val wcdma = CellularReading(CellState.IN_SERVICE, CellMode.WCDMA, CellSignal(CellRat.WCDMA, -85, -8), 0, 0L)
        val f = fields(wcdma, lteCells)
        assertEquals(InfoValue.Missing, f[R.string.datasource_cell_psc])
        assertEquals(InfoValue.Missing, f[R.string.datasource_cell_uarfcn])
    }

    @Test
    fun `every mode has a label`() {
        assertEquals(CellMode.entries.size, CellMode.entries.map(::modeLabel).toSet().size)
        assertEquals(R.string.datasource_cell_psc, cellIdLabel(CellRat.WCDMA))
        assertEquals(R.string.datasource_cell_cpid, cellIdLabel(CellRat.TDSCDMA))
        assertEquals(R.string.datasource_cell_uarfcn, channelLabel(CellRat.TDSCDMA))
        assertEquals(R.string.datasource_cell_arfcn, channelLabel(CellRat.GSM))
    }
}
