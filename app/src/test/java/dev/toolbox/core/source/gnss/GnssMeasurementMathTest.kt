package dev.toolbox.core.source.gnss

import android.location.GnssMeasurement
import android.location.GnssStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GnssMeasurementMathTest {

    private val gps = GnssStatus.CONSTELLATION_GPS
    private val bds = GnssStatus.CONSTELLATION_BEIDOU
    private val gal = GnssStatus.CONSTELLATION_GALILEO
    private val glo = GnssStatus.CONSTELLATION_GLONASS
    private val qzss = GnssStatus.CONSTELLATION_QZSS
    private val irnss = GnssStatus.CONSTELLATION_IRNSS
    private val sbas = GnssStatus.CONSTELLATION_SBAS
    private val unknown = GnssStatus.CONSTELLATION_UNKNOWN

    private fun mhz(v: Double) = v * 1e6

    private fun obs(
        type: Int,
        svid: Int,
        mhz: Double?,
        cn0: Double = 40.0,
        agc: Double? = null,
    ) = GnssObservation(type, svid, mhz?.let { it * 1e6 }, cn0, 0.0, 0, agc)

    // ── 星座、编号 ──

    @Test
    fun `constellation letters follow rinex`() {
        assertEquals(
            listOf('G', 'C', 'E', 'R', 'J', 'I', 'S', '?'),
            listOf(gps, bds, gal, glo, qzss, irnss, sbas, unknown).map(::constellationLetter),
        )
        assertEquals(listOf(gps, bds, gal, glo, qzss, irnss, sbas), CONSTELLATION_ORDER)
    }

    @Test
    fun `satellite labels pad to two digits and map qzss and sbas prns`() {
        assertEquals("G05", satelliteLabel(gps, 5))
        assertEquals("C23", satelliteLabel(bds, 23))
        assertEquals("E07", satelliteLabel(gal, 7))
        assertEquals("R09", satelliteLabel(glo, 9))
        // GLONASS 不知道轨位时：频道号 + 100，照原样
        assertEquals("R93", satelliteLabel(glo, 93))
        assertEquals("J01", satelliteLabel(qzss, 193))
        assertEquals("J10", satelliteLabel(qzss, 202))
        assertEquals("S31", satelliteLabel(sbas, 131))
        assertEquals("I02", satelliteLabel(irnss, 2))
        assertEquals("?05", satelliteLabel(unknown, 5))
    }

    // ── 频段 ──

    @Test
    fun `carrier frequency maps to the band name of each constellation`() {
        assertEquals("L1", bandOf(gps, mhz(1575.42)))
        assertEquals("L2", bandOf(gps, mhz(1227.60)))
        assertEquals("L5", bandOf(gps, mhz(1176.45)))

        assertEquals("B1I", bandOf(bds, mhz(1561.098)))
        assertEquals("B1C", bandOf(bds, mhz(1575.42)))
        assertEquals("B2a", bandOf(bds, mhz(1176.45)))
        assertEquals("B2I", bandOf(bds, mhz(1207.14)))
        assertEquals("B3I", bandOf(bds, mhz(1268.52)))

        assertEquals("E1", bandOf(gal, mhz(1575.42)))
        assertEquals("E5a", bandOf(gal, mhz(1176.45)))
        assertEquals("E5b", bandOf(gal, mhz(1207.14)))
        assertEquals("E6", bandOf(gal, mhz(1278.75)))

        assertEquals("L1", bandOf(qzss, mhz(1575.42)))
        assertEquals("L5", bandOf(qzss, mhz(1176.45)))
        assertEquals("L1", bandOf(sbas, mhz(1575.42)))
        assertEquals("L5", bandOf(irnss, mhz(1176.45)))
        assertEquals("S", bandOf(irnss, mhz(2492.028)))
    }

    @Test
    fun `glonass fdma channels all land in g1 or g2`() {
        // k = −7、0、+1、+6
        listOf(1598.0625, 1602.0, 1602.5625, 1605.375).forEach { assertEquals("$it", "G1", bandOf(glo, mhz(it))) }
        listOf(1242.9375, 1246.0, 1248.625).forEach { assertEquals("$it", "G2", bandOf(glo, mhz(it))) }
        assertEquals("G3", bandOf(glo, mhz(1202.025)))
    }

    @Test
    fun `missing frequency means the primary band`() {
        assertEquals("L1", bandOf(gps, null))
        assertEquals("E1", bandOf(gal, null))
        assertEquals("G1", bandOf(glo, null))
        assertEquals("B1I", bandOf(bds, null))
        assertEquals("L5", bandOf(irnss, null))
        // 不合理的值也按主频点
        assertEquals("L1", bandOf(gps, 0.0))
        assertEquals("L1", bandOf(gps, Double.NaN))
    }

    @Test
    fun `unmatched frequencies are written as whole megahertz`() {
        assertEquals("1192", bandOf(gps, mhz(1191.795)))
        // 不认识的星座按通用名猜
        assertEquals("L1", bandOf(unknown, mhz(1575.42)))
        assertEquals("1561", bandOf(unknown, mhz(1561.098)))
    }

    // ── 载波相位 ──

    @Test
    fun `adr state picks reset and cycle slip over valid`() {
        val valid = GnssMeasurement.ADR_STATE_VALID
        val reset = GnssMeasurement.ADR_STATE_RESET
        val slip = GnssMeasurement.ADR_STATE_CYCLE_SLIP
        val halfCycle = GnssMeasurement.ADR_STATE_HALF_CYCLE_RESOLVED
        assertEquals(AdrState.INVALID, adrStateOf(0))
        assertEquals(AdrState.VALID, adrStateOf(valid))
        assertEquals(AdrState.VALID, adrStateOf(valid or halfCycle))
        assertEquals(AdrState.RESET, adrStateOf(valid or reset))
        assertEquals(AdrState.CYCLE_SLIP, adrStateOf(valid or slip))
        assertEquals(AdrState.RESET, adrStateOf(reset or slip))
        assertEquals(AdrState.INVALID, adrStateOf(halfCycle))
    }

    // ── 双频、排序 ──

    @Test
    fun `dual frequency counts satellites seen on two or more bands`() {
        val list = listOf(
            obs(gps, 12, 1575.42), obs(gps, 12, 1176.45),
            obs(gal, 7, 1575.42), obs(gal, 7, 1176.45), obs(gal, 7, 1207.14),
            obs(bds, 23, 1561.098),
            // 同一颗星同一个频段报两条不算双频
            obs(gps, 5, 1575.42), obs(gps, 5, 1575.42),
            // 编号一样但不是同一个星座
            obs(glo, 12, 1602.0),
        )
        assertEquals(2, dualFrequencyCount(list))
        assertEquals(0, dualFrequencyCount(emptyList()))
    }

    @Test
    fun `observations sort by cn0 with a stable tie break`() {
        val a = obs(gps, 5, 1575.42, cn0 = 30.0)
        val b = obs(gps, 12, 1575.42, cn0 = 45.0)
        val c = obs(gps, 2, 1575.42, cn0 = 30.0)
        // 一样的 C/N0 按行键（"1:2:L1" < "1:5:L1"）
        assertEquals(listOf(b, c, a), sortedByCn0(listOf(a, b, c)))
        assertEquals("1:12:L1", b.rowKey())
    }

    // ── AGC ──

    @Test
    fun `agc prefers the epoch list and gps l1`() {
        val agc = listOf(
            GnssAgc(gal, mhz(1575.42), -3.0),
            GnssAgc(gps, mhz(1575.42), -2.0),
            GnssAgc(gps, mhz(1176.45), 5.0),
        )
        assertEquals(-2.0, agcL1Db(agc, listOf(obs(gps, 1, 1575.42, agc = 9.0)))!!, 1e-9)
    }

    @Test
    fun `agc without gps averages other l1 entries`() {
        val agc = listOf(GnssAgc(gal, mhz(1575.42), -3.0), GnssAgc(bds, mhz(1575.42), -1.0), GnssAgc(bds, mhz(1561.098), 7.0))
        assertEquals(-2.0, agcL1Db(agc, emptyList())!!, 1e-9)
    }

    @Test
    fun `agc falls back to per measurement values before android 13`() {
        val list = listOf(
            obs(gps, 1, 1575.42, agc = 1.5),
            obs(gps, 2, null, agc = 2.5),
            obs(gps, 3, 1176.45, agc = 9.0),
            obs(gps, 4, 1575.42, agc = Double.NaN),
        )
        assertEquals(2.0, agcL1Db(emptyList(), list)!!, 1e-9)
        assertNull(agcL1Db(emptyList(), listOf(obs(gps, 1, 1575.42))))
        assertNull(agcL1Db(listOf(GnssAgc(gps, mhz(1176.45), 1.0)), emptyList()))
    }

    @Test
    fun `agcL5 reads the epoch list from Android 13 on`() {
        val agc = listOf(
            GnssAgc(gps, mhz(1575.42), -1.0),
            GnssAgc(gps, mhz(1176.45), -3.0),
            GnssAgc(gal, mhz(1176.45), -5.0),
        )
        // 有 GPS 的就只取 GPS 的
        assertEquals(-3.0, agcL5Db(agc, emptyList())!!, 1e-9)
        // 没有 GPS 时取这一档上其他星座的
        assertEquals(-5.0, agcL5Db(agc.drop(2), emptyList())!!, 1e-9)
        assertNull(agcL5Db(agc.take(1), emptyList()))
    }

    @Test
    fun `agcL5 falls back to per-observation values before Android 13`() {
        val observations = listOf(obs(gps, 1, 1575.42, agc = -1.0), obs(gps, 2, 1176.45, agc = -2.0), obs(gps, 3, 1176.45, agc = -4.0))
        assertEquals(-3.0, agcL5Db(emptyList(), observations)!!, 1e-9)
        assertNull(agcL5Db(emptyList(), listOf(obs(gps, 1, 1176.45))))
    }
}
