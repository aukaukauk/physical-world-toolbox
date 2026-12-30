package dev.toolbox.feature.datasource.radio

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellInfoSnapshot
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.wifi.WifiChannelWidth
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.feature.cellsignal.CellRecording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioRecordingTest {

    private fun assertUniqueKeys(columns: List<RecordColumn>) {
        assertEquals(columns.size, columns.map { it.key }.toSet().size)
    }

    // ── Wi-Fi ──

    @Test
    fun `wifi connected reading fills every column`() {
        assertUniqueKeys(WifiDetailRecording.COLUMNS)
        val out = DoubleArray(WifiDetailRecording.COLUMNS.size)
        val r = WifiReading(
            link = WifiLink.CONNECTED,
            rssiDbm = -58,
            frequencyMhz = 5180,
            linkSpeedMbps = 866,
            channelWidth = WifiChannelWidth.MHZ_80_PLUS_80,
            timestampNanos = 0L,
        )
        WifiDetailRecording.fill(r, out)
        assertEquals(listOf(2.0, -58.0, 5180.0, 36.0, 866.0, 160.0), out.toList())
    }

    @Test
    fun `wifi off or disconnected keeps only the link state`() {
        val out = DoubleArray(WifiDetailRecording.COLUMNS.size)
        WifiDetailRecording.fill(WifiReading(WifiLink.DISCONNECTED, rssiDbm = -70, timestampNanos = 0L), out)
        assertEquals(WifiDetailRecording.LINK_DISCONNECTED, out[0], 0.0)
        assertTrue(out.drop(1).all { it.isNaN() })
        WifiDetailRecording.fill(WifiReading(WifiLink.OFF, timestampNanos = 0L), out)
        assertEquals(WifiDetailRecording.LINK_OFF, out[0], 0.0)
    }

    @Test
    fun `wifi without location has no width`() {
        val out = DoubleArray(WifiDetailRecording.COLUMNS.size)
        WifiDetailRecording.fill(WifiReading(WifiLink.CONNECTED, rssiDbm = -40, frequencyMhz = 2412, timestampNanos = 0L), out)
        assertEquals(1.0, out[3], 0.0)
        assertTrue(out[4].isNaN())
        assertTrue(out[5].isNaN())
    }

    // ── 蜂窝 ──

    private val cellOut = DoubleArray(CellularDetailRecording.COLUMNS.size)

    private fun col(key: String) = CellularDetailRecording.COLUMNS.indexOfFirst { it.key == key }.also { require(it >= 0) }

    private val lteCells = CellInfoSnapshot(
        listOf(
            CellIdentityInfo(CellRat.LTE, registered = true, bands = listOf(3), pci = 214, channel = 1650, bandwidthKhz = 20_000),
            CellIdentityInfo(CellRat.LTE, registered = false, pci = 87, channel = 1650),
        ),
        0L,
    )

    @Test
    fun `the shared columns and codes match the cell signal tool`() {
        // 同一个量在工具页和数据源页都录：key、名称、单位、顺序、编码都一样
        val tool = CellRecording.COLUMNS
        assertEquals(tool, CellularDetailRecording.COLUMNS.take(tool.size))
        assertEquals(listOf("band", "bandwidth"), CellularDetailRecording.COLUMNS.drop(tool.size).map { it.key })
    }

    @Test
    fun `lte fills lte columns and identity`() {
        assertUniqueKeys(CellularDetailRecording.COLUMNS)
        val r = CellularReading(CellState.IN_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, -97, -11, 14), 0, 0L)
        CellularDetailRecording.fill(r, lteCells, cellOut)
        assertEquals(1.0, cellOut[col("service")], 0.0)
        assertEquals(5.0, cellOut[col("mode")], 0.0)
        assertEquals(-97.0, cellOut[col("lte_rsrp")], 0.0)
        assertEquals(-11.0, cellOut[col("lte_rsrq")], 0.0)
        assertEquals(14.0, cellOut[col("lte_rssnr")], 0.0)
        assertTrue(cellOut[col("nr_ss_rsrp")].isNaN())
        assertTrue(cellOut[col("gsm_rssi")].isNaN())
        assertEquals(1.0, cellOut[col("slot")], 0.0)
        assertEquals(214.0, cellOut[col("pci")], 0.0)
        assertEquals(1650.0, cellOut[col("channel")], 0.0)
        assertEquals(3.0, cellOut[col("band")], 0.0)
        assertEquals(20.0, cellOut[col("bandwidth")], 0.0)
    }

    @Test
    fun `without location permission identity columns are empty`() {
        val r = CellularReading(CellState.IN_SERVICE, CellMode.NR_NSA, CellSignal(CellRat.LTE, -90, -9, 20), 1, 0L)
        CellularDetailRecording.fill(r, null, cellOut)
        assertEquals(6.0, cellOut[col("mode")], 0.0)
        assertEquals(-90.0, cellOut[col("lte_rsrp")], 0.0)
        assertTrue(cellOut[col("nr_ss_rsrp")].isNaN()) // NSA 的信号是 LTE 锚点
        assertEquals(2.0, cellOut[col("slot")], 0.0)
        for (k in listOf("pci", "channel", "band", "bandwidth")) assertTrue(cellOut[col(k)].isNaN())
    }

    @Test
    fun `cell info that has not come for a while is not taken for the present one`() {
        val r = CellularReading(CellState.IN_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, -95, -11, 8), 0, lteCells.timestampNanos + CellRecording.CELL_INFO_STALE_NANOS + 1)
        CellularDetailRecording.fill(r, lteCells, cellOut)
        assertEquals(-95.0, cellOut[col("lte_rsrp")], 0.0)
        assertTrue(cellOut[col("pci")].isNaN())
    }

    @Test
    fun `rat switch moves the reading to another column`() {
        val r = CellularReading(CellState.IN_SERVICE, CellMode.WCDMA, CellSignal(CellRat.WCDMA, -88, -9), 0, 0L)
        // 小区信息还是切换前的 LTE：不混用
        CellularDetailRecording.fill(r, lteCells, cellOut)
        assertEquals(3.0, cellOut[col("mode")], 0.0)
        assertEquals(-88.0, cellOut[col("wcdma_rscp")], 0.0)
        assertEquals(-9.0, cellOut[col("wcdma_ecno")], 0.0)
        assertTrue(cellOut[col("lte_rsrp")].isNaN())
        assertTrue(cellOut[col("pci")].isNaN())
    }

    @Test
    fun `out of service keeps only the state and the slot`() {
        CellularDetailRecording.fill(CellularReading(CellState.AIRPLANE, null, null, null, 0L), lteCells, cellOut)
        assertEquals(-2.0, cellOut[col("service")], 0.0)
        assertTrue(cellOut.drop(1).all { it.isNaN() })
        // 无服务时系统可能还留着上一次的制式和信号：不写
        val stale = CellularReading(CellState.NO_SERVICE, CellMode.LTE, CellSignal(CellRat.LTE, -120, -19, -3), 0, 0L)
        CellularDetailRecording.fill(stale, lteCells, cellOut)
        assertEquals(0.0, cellOut[col("service")], 0.0)
        assertEquals(1.0, cellOut[col("slot")], 0.0)
        assertTrue(cellOut.filterIndexed { i, _ -> i != col("service") && i != col("slot") }.all { it.isNaN() })
    }

    @Test
    fun `band falls back to the earfcn only for lte`() {
        assertEquals(3, CellularDetailRecording.bandNumber(CellRat.LTE, emptyList(), 1650))
        assertEquals(78, CellularDetailRecording.bandNumber(CellRat.NR, listOf(78, 41), 636_666))
        assertEquals(null, CellularDetailRecording.bandNumber(CellRat.NR, emptyList(), 636_666))
    }
}
