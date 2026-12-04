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
import org.junit.Assert.assertTrue
import org.junit.Test

class CellRecordingTest {

    private val sec = 1_000_000_000L
    private val columns = CellRecording.COLUMNS

    private fun reading(state: CellState?, mode: CellMode?, signal: CellSignal?, slot: Int? = 0, t: Long = 20 * sec) =
        CellularReading(state, mode, signal, slot, t)

    /** 下标 → 这一行的值；没列出的下标都应该是 NaN。 */
    private fun assertRow(row: DoubleArray, expected: Map<Int, Double>) {
        assertEquals(columns.size, row.size)
        for (i in row.indices) {
            val want = expected[i]
            if (want == null) {
                assertTrue("${columns[i].key} 应为空，实际 ${row[i]}", row[i].isNaN())
            } else {
                assertEquals(columns[i].key, want, row[i], 0.0)
            }
        }
    }

    // ── 列定义 ──

    @Test
    fun `column keys are valid and unique`() {
        val keys = columns.map { it.key }
        assertTrue(keys.all { Regex("[a-z0-9_]+").matches(it) })
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(columns.all { it.label.isNotBlank() })
    }

    @Test
    fun `column indices line up with keys`() {
        val byIndex = mapOf(
            CellRecording.SERVICE to "service",
            CellRecording.MODE to "mode",
            CellRecording.SLOT to "slot",
            CellRecording.LTE_RSRP to "lte_rsrp",
            CellRecording.LTE_RSRQ to "lte_rsrq",
            CellRecording.LTE_RSSNR to "lte_rssnr",
            CellRecording.NR_SS_RSRP to "nr_ss_rsrp",
            CellRecording.NR_SS_RSRQ to "nr_ss_rsrq",
            CellRecording.NR_SS_SINR to "nr_ss_sinr",
            CellRecording.WCDMA_RSCP to "wcdma_rscp",
            CellRecording.WCDMA_ECNO to "wcdma_ecno",
            CellRecording.TDSCDMA_RSCP to "tdscdma_rscp",
            CellRecording.GSM_RSSI to "gsm_rssi",
            CellRecording.CDMA_RSSI to "cdma_rssi",
            CellRecording.PCI to "pci",
            CellRecording.CHANNEL to "channel",
        )
        assertEquals(columns.size, byIndex.size)
        byIndex.forEach { (i, key) -> assertEquals(key, columns[i].key) }
    }

    @Test
    fun `code tables are written in the column labels`() {
        val service = columns[CellRecording.SERVICE].label
        CellState.entries.forEach { s ->
            val code = CellRecording.serviceCode(s).toInt()
            assertTrue("$s → $code 不在列名里", service.contains(if (code < 0) "−${-code} " else "$code "))
        }
        val mode = columns[CellRecording.MODE].label
        val names = mapOf(
            CellMode.GSM to "GSM", CellMode.CDMA to "CDMA", CellMode.WCDMA to "WCDMA", CellMode.TDSCDMA to "TD-SCDMA",
            CellMode.LTE to "LTE", CellMode.NR_NSA to "5G NSA", CellMode.NR_SA to "5G SA",
        )
        assertEquals(CellMode.entries.size, names.size)
        names.forEach { (m, name) ->
            assertTrue("$m 不在列名里", mode.contains("${CellRecording.modeCode(m).toInt()} $name"))
        }
        // 编码各不相同
        assertEquals(CellMode.entries.size, CellMode.entries.map { CellRecording.modeCode(it) }.toSet().size)
        assertEquals(CellState.entries.size, CellState.entries.map { CellRecording.serviceCode(it) }.toSet().size)
        assertTrue(CellRecording.serviceCode(null).isNaN())
        assertTrue(CellRecording.modeCode(null).isNaN())
    }

    // ── 各制式的映射 ──

    @Test
    fun `lte fills only the lte columns`() {
        val row = CellRecording.row(reading(CellState.IN_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, -97, -11, 14)), null)
        assertRow(
            row,
            mapOf(
                CellRecording.SERVICE to 1.0, CellRecording.MODE to 5.0, CellRecording.SLOT to 1.0,
                CellRecording.LTE_RSRP to -97.0, CellRecording.LTE_RSRQ to -11.0, CellRecording.LTE_RSSNR to 14.0,
            ),
        )
    }

    @Test
    fun `nsa keeps the lte anchor in the lte columns`() {
        val row = CellRecording.row(reading(CellState.IN_SERVICE, CellMode.NR_NSA, CellSignal(CellRat.LTE, -90, null, 8)), null)
        assertRow(
            row,
            mapOf(
                CellRecording.SERVICE to 1.0, CellRecording.MODE to 6.0, CellRecording.SLOT to 1.0,
                CellRecording.LTE_RSRP to -90.0, CellRecording.LTE_RSSNR to 8.0,
            ),
        )
    }

    @Test
    fun `nr sa fills only the nr columns`() {
        val row = CellRecording.row(reading(CellState.IN_SERVICE, CellMode.NR_SA, CellSignal(CellRat.NR, -88, -11, 9), slot = 1), null)
        assertRow(
            row,
            mapOf(
                CellRecording.SERVICE to 1.0, CellRecording.MODE to 7.0, CellRecording.SLOT to 2.0,
                CellRecording.NR_SS_RSRP to -88.0, CellRecording.NR_SS_RSRQ to -11.0, CellRecording.NR_SS_SINR to 9.0,
            ),
        )
    }

    @Test
    fun `legacy rats fill their own columns`() {
        fun row(mode: CellMode, signal: CellSignal) = CellRecording.row(reading(CellState.IN_SERVICE, mode, signal, slot = null), null)
        assertRow(
            row(CellMode.WCDMA, CellSignal(CellRat.WCDMA, -85, -7)),
            mapOf(CellRecording.SERVICE to 1.0, CellRecording.MODE to 3.0, CellRecording.WCDMA_RSCP to -85.0, CellRecording.WCDMA_ECNO to -7.0),
        )
        assertRow(
            row(CellMode.TDSCDMA, CellSignal(CellRat.TDSCDMA, -80)),
            mapOf(CellRecording.SERVICE to 1.0, CellRecording.MODE to 4.0, CellRecording.TDSCDMA_RSCP to -80.0),
        )
        assertRow(
            row(CellMode.GSM, CellSignal(CellRat.GSM, -73)),
            mapOf(CellRecording.SERVICE to 1.0, CellRecording.MODE to 1.0, CellRecording.GSM_RSSI to -73.0),
        )
        assertRow(
            row(CellMode.CDMA, CellSignal(CellRat.CDMA, -90)),
            mapOf(CellRecording.SERVICE to 1.0, CellRecording.MODE to 2.0, CellRecording.CDMA_RSSI to -90.0),
        )
    }

    @Test
    fun `missing values are NaN, never zero`() {
        val row = CellRecording.row(reading(CellState.IN_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, null, null, null)), null)
        assertRow(row, mapOf(CellRecording.SERVICE to 1.0, CellRecording.MODE to 5.0, CellRecording.SLOT to 1.0))
    }

    @Test
    fun `no service, no sim, airplane and unknown keep only the state`() {
        // 状态不在服务中时就算带着信号也不写（不把断网前的值当成现在的）
        val stale = CellSignal(CellRat.LTE, -100, -12, 3)
        assertRow(CellRecording.row(reading(CellState.NO_SERVICE, null, stale), null), mapOf(CellRecording.SERVICE to 0.0, CellRecording.SLOT to 1.0))
        assertRow(CellRecording.row(reading(CellState.NO_SIM, null, null, slot = null), null), mapOf(CellRecording.SERVICE to -1.0))
        assertRow(CellRecording.row(reading(CellState.AIRPLANE, null, null, slot = null), null), mapOf(CellRecording.SERVICE to -2.0))
        assertRow(CellRecording.row(reading(null, null, null, slot = null), null), emptyMap())
    }

    // ── 服务小区 ──

    private fun lteCell(pci: Int, channel: Int, registered: Boolean = true, connection: CellConnection? = CellConnection.PRIMARY) =
        CellIdentityInfo(CellRat.LTE, registered, pci = pci, channel = channel, signal = CellSignal(CellRat.LTE, -97), connection = connection)

    private fun snapshot(updated: Long = 18 * sec) = SimCellsSnapshot(
        sims = listOf(
            SimCells(0, 1, "A", isDataSim = true, cells = listOf(lteCell(214, 1300), lteCell(87, 1300, registered = false, connection = CellConnection.NONE)), updatedNanos = updated),
            SimCells(
                1, 2, "B", isDataSim = false,
                cells = listOf(CellIdentityInfo(CellRat.NR, true, pci = 501, channel = 633_984, signal = CellSignal(CellRat.NR, -88))),
                updatedNanos = updated,
            ),
        ),
        locationOn = true,
        timestampNanos = updated,
    )

    private val lteReading = reading(CellState.IN_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, -97, -11, 14), slot = 0)

    @Test
    fun `serving cell of the same slot and rat gives pci and channel`() {
        val row = CellRecording.row(lteReading, snapshot())
        assertEquals(214.0, row[CellRecording.PCI], 0.0)
        assertEquals(1300.0, row[CellRecording.CHANNEL], 0.0)
    }

    @Test
    fun `identity is NaN without permission, on another slot, another rat or stale info`() {
        fun ids(r: CellularReading, c: SimCellsSnapshot?) = CellRecording.row(r, c).let { it[CellRecording.PCI] to it[CellRecording.CHANNEL] }
        fun assertNoIds(p: Pair<Double, Double>) = assertTrue(p.first.isNaN() && p.second.isNaN())
        // 没有权限：没有小区信息
        assertNoIds(ids(lteReading, null))
        // 换卡的那几秒：读数已经是卡槽 2，卡槽 2 里没有 LTE 服务小区，不拿卡槽 1 的充数
        assertNoIds(ids(lteReading.copy(slotIndex = 1), snapshot()))
        // 卡槽里没有这张卡
        assertNoIds(ids(lteReading.copy(slotIndex = 3), snapshot()))
        // 制式对不上：读数是 GSM，服务小区是 LTE
        assertNoIds(ids(reading(CellState.IN_SERVICE, CellMode.GSM, CellSignal(CellRat.GSM, -70), slot = 0), snapshot()))
        // 小区信息太旧
        assertNoIds(ids(lteReading, snapshot(updated = 20 * sec - CellRecording.CELL_INFO_STALE_NANOS - 1)))
        // 不在服务中
        assertNoIds(ids(reading(CellState.NO_SERVICE, null, null, slot = 0), snapshot()))
    }

    @Test
    fun `unknown slot falls back to the data sim`() {
        val row = CellRecording.row(lteReading.copy(slotIndex = null), snapshot())
        assertEquals(214.0, row[CellRecording.PCI], 0.0)
        val nr = CellRecording.row(reading(CellState.IN_SERVICE, CellMode.NR_SA, CellSignal(CellRat.NR, -88), slot = 1), snapshot())
        assertEquals(501.0, nr[CellRecording.PCI], 0.0)
        assertEquals(633_984.0, nr[CellRecording.CHANNEL], 0.0)
    }
}
