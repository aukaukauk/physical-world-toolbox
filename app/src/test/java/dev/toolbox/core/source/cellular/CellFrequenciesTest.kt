package dev.toolbox.core.source.cellular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CellFrequenciesTest {

    private fun near(expected: Double, actual: Double?) {
        if (actual == null) throw AssertionError("expected $expected, got null")
        assertEquals(expected, actual, 1e-6)
    }

    // ── LTE ──

    @Test
    fun `lte earfcn to downlink frequency`() {
        near(2120.0, CellFrequencies.lteDownlinkMhz(100)) // B1
        near(1815.0, CellFrequencies.lteDownlinkMhz(1300)) // B3，国内常见
        near(939.0, CellFrequencies.lteDownlinkMhz(3590)) // B8
        near(1895.0, CellFrequencies.lteDownlinkMhz(38_400)) // B39
        near(2624.6, CellFrequencies.lteDownlinkMhz(40_936)) // B41
        near(2110.0, CellFrequencies.lteDownlinkMhz(66_436)) // B66 起点
        // 表里的空档
        assertNull(CellFrequencies.lteDownlinkMhz(10_500))
        assertNull(CellFrequencies.lteDownlinkMhz(300_000))
    }

    @Test
    fun `lte offset table lines up with the band lookup`() {
        CellFrequencies.lteBands.forEach { band ->
            val offset = CellFrequencies.lteOffset(band) ?: throw AssertionError("B$band 没有起点")
            assertEquals("B$band 起点", band, CellularMath.lteBandOf(offset))
            if (offset > 0) assertNotEquals("B$band 起点之前", band, CellularMath.lteBandOf(offset - 1))
        }
    }

    // ── NR ──

    @Test
    fun `nr arfcn uses the global raster`() {
        near(3509.76, CellFrequencies.nrMhz(633_984)) // n78
        near(2524.95, CellFrequencies.nrMhz(504_990)) // n41
        near(3000.0, CellFrequencies.nrMhz(600_000))
        near(2999.995, CellFrequencies.nrMhz(599_999))
        near(24_250.08, CellFrequencies.nrMhz(2_016_667))
        assertNull(CellFrequencies.nrMhz(3_279_166))
        assertNull(CellFrequencies.nrMhz(-1))
    }

    // ── WCDMA、TD-SCDMA、GSM ──

    @Test
    fun `wcdma uarfcn to band and frequency`() {
        assertEquals(1, CellFrequencies.utraBandOf(10_713))
        near(2142.6, CellFrequencies.utraDownlinkMhz(10_713))
        assertEquals(8, CellFrequencies.utraBandOf(2950))
        near(930.0, CellFrequencies.utraDownlinkMhz(2950))
        assertNull(CellFrequencies.utraBandOf(100))
        assertNull(CellFrequencies.utraDownlinkMhz(100))
    }

    @Test
    fun `tdscdma bands`() {
        assertEquals("A", CellFrequencies.tdscdmaBandOf(10_087))
        near(2017.4, CellFrequencies.tdscdmaMhz(10_087))
        assertEquals("F", CellFrequencies.tdscdmaBandOf(9500))
        assertEquals("E", CellFrequencies.tdscdmaBandOf(11_800))
        assertNull(CellFrequencies.tdscdmaBandOf(5000))
        assertNull(CellFrequencies.tdscdmaMhz(5000))
    }

    @Test
    fun `gsm arfcn to band and frequency, ambiguous range gives nothing`() {
        near(935.2, CellFrequencies.gsmDownlinkMhz(1))
        near(959.8, CellFrequencies.gsmDownlinkMhz(124))
        near(925.2, CellFrequencies.gsmDownlinkMhz(975)) // E-GSM
        near(869.2, CellFrequencies.gsmDownlinkMhz(128))
        near(1865.0, CellFrequencies.gsmDownlinkMhz(811))
        assertNull(CellFrequencies.gsmDownlinkMhz(600)) // DCS 1800 和 PCS 1900 都有
        assertEquals("GSM 900", CellFrequencies.gsmBandOf(60))
        assertEquals("GSM 900", CellFrequencies.gsmBandOf(1000))
        assertEquals("GSM 850", CellFrequencies.gsmBandOf(190))
        assertEquals("DCS 1800", CellFrequencies.gsmBandOf(850))
        assertNull(CellFrequencies.gsmBandOf(600))
    }

    @Test
    fun `downlink and band label pick the formula by rat`() {
        near(1815.0, CellFrequencies.downlinkMhz(CellRat.LTE, 1300))
        near(3509.76, CellFrequencies.downlinkMhz(CellRat.NR, 633_984))
        near(2142.6, CellFrequencies.downlinkMhz(CellRat.WCDMA, 10_713))
        near(935.2, CellFrequencies.downlinkMhz(CellRat.GSM, 1))
        assertNull(CellFrequencies.downlinkMhz(CellRat.CDMA, 100))
        assertNull(CellFrequencies.downlinkMhz(CellRat.LTE, null))

        assertEquals("B3", CellFrequencies.bandLabel(CellIdentityInfo(CellRat.LTE, true, channel = 1300)))
        // 系统报告的频段优先
        assertEquals("B39", CellFrequencies.bandLabel(CellIdentityInfo(CellRat.LTE, true, bands = listOf(39), channel = 1300)))
        assertEquals("n78", CellFrequencies.bandLabel(CellIdentityInfo(CellRat.NR, true, bands = listOf(78))))
        assertNull(CellFrequencies.bandLabel(CellIdentityInfo(CellRat.NR, true, channel = 633_984)))
        assertEquals("B1", CellFrequencies.bandLabel(CellIdentityInfo(CellRat.WCDMA, true, channel = 10_713)))
        assertEquals("A", CellFrequencies.bandLabel(CellIdentityInfo(CellRat.TDSCDMA, true, channel = 10_087)))
        assertEquals("DCS 1800", CellFrequencies.bandLabel(CellIdentityInfo(CellRat.GSM, true, channel = 850)))
        assertNull(CellFrequencies.bandLabel(CellIdentityInfo(CellRat.CDMA, true, channel = 100)))
    }

    @Test
    fun `frequency text drops trailing zeros`() {
        assertEquals("1815", CellFrequencies.mhzText(1815.0))
        assertEquals("2496.5", CellFrequencies.mhzText(2496.5))
        assertEquals("3509.76", CellFrequencies.mhzText(3509.76))
        assertEquals("2999.995", CellFrequencies.mhzText(2999.995))
    }

    // ── 小区身份的几个新字段 ──

    @Test
    fun `connection status, plmn parts and 64 bit ids`() {
        assertEquals(CellConnection.PRIMARY, CellularMath.connectionOf(CellularMath.CONNECTION_PRIMARY_SERVING))
        assertEquals(CellConnection.SECONDARY, CellularMath.connectionOf(CellularMath.CONNECTION_SECONDARY_SERVING))
        assertEquals(CellConnection.NONE, CellularMath.connectionOf(CellularMath.CONNECTION_NONE))
        assertNull(CellularMath.connectionOf(Int.MAX_VALUE))

        assertEquals("460", CellularMath.plmnPart("460", 3..3))
        assertEquals("00", CellularMath.plmnPart(" 00 ", 2..3))
        assertNull(CellularMath.plmnPart("", 2..3))
        assertNull(CellularMath.plmnPart(null, 2..3))
        assertNull(CellularMath.plmnPart("46a", 3..3))
        assertNull(CellularMath.plmnPart("4600", 2..3))

        assertEquals(123_456_789L, CellularMath.valid(123_456_789L, CellularMath.LTE_ECI))
        assertNull(CellularMath.valid(CellularMath.UNAVAILABLE_LONG, CellularMath.NR_NCI))
        assertNull(CellularMath.valid(Int.MAX_VALUE.toLong(), CellularMath.NR_NCI))
        assertNull(CellularMath.valid(268_435_456L, CellularMath.LTE_ECI))
        assertEquals(68_719_476_735L, CellularMath.valid(68_719_476_735L, CellularMath.NR_NCI))
    }
}
