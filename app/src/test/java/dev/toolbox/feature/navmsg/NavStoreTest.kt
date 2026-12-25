package dev.toolbox.feature.navmsg

import dev.toolbox.core.source.gnss.GnssNavMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavStoreTest {

    private val week = 2288
    private val store = NavStore()

    private fun gps(svid: Int, frame: LnavFrame, subframe: Int, page: Int = -1, status: Int = 1) =
        GnssNavMessage(NavTypes.GPS_L1CA, svid, page, subframe, status, frame.bytes())

    private fun gal(svid: Int, builder: InavWordBuilder, type: Int) =
        GnssNavMessage(NavTypes.GALILEO_INAV, svid, -1, type, 1, builder.page())

    private fun other(type: Int, svid: Int) = GnssNavMessage(type, svid, 1, 2, 0, ByteArray(40) { it.toByte() })

    private fun accept(vararg messages: GnssNavMessage) = messages.forEach { store.accept(it, week) }

    private fun row(constellation: Int, svid: Int) =
        store.snapshot().satellites.single { it.constellation == constellation && it.svid == svid }

    /** 校验位全部清零的子帧 1（有的芯片这样交）。 */
    private fun clearedClock(status: Int) = GnssNavMessage(
        NavTypes.GPS_L1CA, 9, -1, 1, status,
        LnavFrame.pack(LnavFrame.clock(240, 5).words(LnavPolarity.RESTORED).map { it and 0x3FFF_FFC0 }),
    )

    @Test
    fun `ephemeris is complete only when the three subframes share a version`() {
        accept(gps(5, LnavFrame.clock(240, iodc = 0x2A5), 1), gps(5, LnavFrame.ephemeris2(iode = 0xA5), 2))
        assertEquals(NavSatDetail.Partial(2, 3, trusted = false), row(1, 5).detail)
        assertEquals(0, store.snapshot().ephemerisSatellites)

        accept(gps(5, LnavFrame.ephemeris3(iode = 0xA5), 3))
        val detail = row(1, 5).detail as NavSatDetail.Ephemeris
        assertEquals(26_559_592.0, detail.semiMajorAxisMeters, 10.0)
        assertEquals(0.0123, detail.eccentricity, 1e-9)
        assertEquals(55.1, detail.inclinationDeg, 1e-6)
        assertEquals(true, detail.healthy)
        assertFalse(detail.trusted)
        assertEquals(1, store.snapshot().ephemerisSatellites)
        assertEquals(2288, store.snapshot().gpsWeek)
        assertEquals(18_000L, store.snapshot().gpsTow)
    }

    @Test
    fun `a subframe with a new version drops the older pages`() {
        accept(
            gps(7, LnavFrame.clock(240, iodc = 0x11), 1),
            gps(7, LnavFrame.ephemeris2(iode = 0x11), 2),
            gps(7, LnavFrame.ephemeris3(iode = 0x11), 3),
        )
        assertTrue(row(1, 7).detail is NavSatDetail.Ephemeris)
        accept(gps(7, LnavFrame.ephemeris2(iode = 0x12), 2))
        assertEquals(NavSatDetail.Partial(1, 3, trusted = false), row(1, 7).detail)
        accept(gps(7, LnavFrame.ephemeris3(iode = 0x12), 3), gps(7, LnavFrame.clock(240, iodc = 0x312), 1))
        assertTrue(row(1, 7).detail is NavSatDetail.Ephemeris)
    }

    @Test
    fun `unhealthy satellites are reported`() {
        accept(
            gps(8, LnavFrame.clock(240, iodc = 1, health = 0x3F), 1),
            gps(8, LnavFrame.ephemeris2(iode = 1), 2),
            gps(8, LnavFrame.ephemeris3(iode = 1), 3),
        )
        assertEquals(false, (row(1, 8).detail as NavSatDetail.Ephemeris).healthy)
    }

    @Test
    fun `counts per constellation and undecoded types`() {
        accept(
            gps(1, LnavFrame.clock(240, 1), 1),
            other(NavTypes.BEIDOU_D1, 23),
            other(NavTypes.BEIDOU_D2, 1),
            other(NavTypes.GLONASS_L1CA, 7),
            other(NavTypes.QZSS_L1CA, 193),
            other(NavTypes.SBAS_L1, 131),
            other(NavTypes.GPS_L5CNAV, 1),
            gal(11, InavWordBuilder(5).put(6, 11, 185), 5),
        )
        val data = store.snapshot()
        assertEquals(8, data.total)
        assertEquals(NavCounts(gps = 2, beidou = 2, galileo = 1, glonass = 1, other = 2), data.counts)
        assertEquals(NavSatDetail.NotDecoded, row(5, 23).detail)
        assertEquals(NavSatDetail.NotDecoded, row(3, 7).detail)
        // 同一颗 GPS 星的 L1 和 L5 电文算在一行
        assertEquals(2, row(1, 1).count)
        // QZSS 的 L1 C/A 能解：格式不认识时只是还没有星历
        assertEquals(NavSatDetail.Partial(0, 3, trusted = false), row(4, 193).detail)
        // 顺序：G、C、E、R、J、S
        assertEquals(listOf(1, 5, 5, 6, 3, 4, 2), data.satellites.map { it.constellation })
        assertEquals(listOf(1, 1, 23, 11, 7, 193, 131), data.satellites.map { it.svid })
    }

    @Test
    fun `recent keeps the newest five with their verdicts`() {
        accept(
            gps(1, LnavFrame.clock(240, 1), 1),
            GnssNavMessage(NavTypes.GPS_L1CA, 2, -1, 1, 0, ByteArray(40)),
            other(NavTypes.BEIDOU_D1, 23),
            gal(11, InavWordBuilder(5), 5),
            GnssNavMessage(NavTypes.GALILEO_INAV, 12, -1, 2, 1, InavWordBuilder(2).page(corruptCrc = true)),
            gps(3, LnavFrame.ionoUtc(), 4, page = 18),
        )
        val recent = store.snapshot().recent
        assertEquals(5, recent.size)
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), recent.map { it.seq })
        assertEquals(
            listOf(NavVerdict.PARITY_OK, NavVerdict.CRC_FAILED, NavVerdict.CRC_OK, NavVerdict.NOT_DECODED, NavVerdict.BAD_FORMAT),
            recent.map { it.verdict },
        )
        assertEquals(4, recent[0].subframe)
        assertEquals(18, recent[0].page)
        assertEquals(5, recent[2].subframe)
        assertEquals(2, recent[3].subframe)
        assertEquals(1, recent[3].page)
        assertEquals("00000000 00000000", recent[4].hex.take(17))
    }

    @Test
    fun `a flipped bit only counts`() {
        val data = LnavFrame.clock(240, 1).bytes()
        data[20] = (data[20].toInt() xor 0x10).toByte()
        accept(GnssNavMessage(NavTypes.GPS_L1CA, 4, -1, 1, 1, data))
        val snapshot = store.snapshot()
        assertEquals(NavVerdict.PARITY_FAILED, snapshot.recent.single().verdict)
        assertNull(snapshot.gpsWeek)
        assertEquals(NavSatDetail.Partial(0, 3, trusted = false), row(1, 4).detail)
    }

    @Test
    fun `gps page 18 sets the ionosphere and announces the leap second`() {
        accept(gps(3, LnavFrame.ionoUtc(), 4, page = 18))
        val data = store.snapshot()
        val iono = checkNotNull(data.gpsIono)
        assertEquals(1.1176e-8, iono.alpha[0], 1e-11)
        assertEquals(-65_536.0, iono.beta[3], 0.0)
        val leap = checkNotNull(data.leap)
        assertEquals(18, leap.current)
        assertEquals(LeapSource.GPS, leap.source)
        assertEquals(19, leap.upcomingValue)
        assertEquals("2024-02-10", NavFormat.date(checkNotNull(leap.upcomingEpochDay)))
    }

    @Test
    fun `qzss page 18 does not replace the gps ionosphere or leap second`() {
        // QZSS 同一页播的是自己那一套：α0 不同，也没有预告闰秒
        val qzss = GnssNavMessage(NavTypes.QZSS_L1CA, 193, 18, 4, 1, LnavFrame.ionoUtc(deltaTlsf = 18).put(68, 8, 30).bytes())
        accept(qzss)
        assertNull(store.snapshot().gpsIono)
        assertNull(store.snapshot().leap)
        accept(gps(3, LnavFrame.ionoUtc(), 4, page = 18), qzss)
        val data = store.snapshot()
        assertEquals(1.1176e-8, checkNotNull(data.gpsIono).alpha[0], 1e-11)
        val leap = checkNotNull(data.leap)
        assertEquals(LeapSource.GPS, leap.source)
        assertEquals(19, leap.upcomingValue)
        // 照样解出来、算进条数
        assertEquals(2, row(NavTypes.QZSS, 193).count)
    }

    @Test
    fun `equal leap values mean no announcement`() {
        accept(gps(3, LnavFrame.ionoUtc(deltaTls = 18, deltaTlsf = 18, wnLsf = 137, dn = 7), 4, page = 18))
        val leap = checkNotNull(store.snapshot().leap)
        assertEquals(18, leap.current)
        assertNull(leap.upcomingEpochDay)
        assertNull(leap.upcomingValue)
    }

    @Test
    fun `the newer of gps and galileo leap seconds is shown`() {
        accept(gps(3, LnavFrame.ionoUtc(deltaTls = 18, deltaTlsf = 18), 4, page = 18))
        val utc = InavWordBuilder(6).put(62, 8, 18).put(86, 8, ((2300 - 1024) % 256).toLong()).put(94, 3, 7).put(97, 8, 19)
        accept(gal(11, utc, 6))
        val leap = checkNotNull(store.snapshot().leap)
        assertEquals(LeapSource.GALILEO, leap.source)
        assertEquals("2024-02-10", NavFormat.date(checkNotNull(leap.upcomingEpochDay)))
        accept(gps(3, LnavFrame.ionoUtc(deltaTls = 18, deltaTlsf = 18), 4, page = 18))
        assertEquals(LeapSource.GPS, checkNotNull(store.snapshot().leap).source)
    }

    @Test
    fun `galileo ephemeris needs four words with the same iodnav`() {
        val one = InavWordBuilder(1).put(6, 10, 77).put(62, 32, LnavFrame.raw(0.0002, -33)).put(94, 32, LnavFrame.raw(5440.6, -19))
        val two = InavWordBuilder(2).put(6, 10, 77).put(48, 32, LnavFrame.raw(56.0 / 180.0, -31))
        accept(gal(11, one, 1), gal(11, two, 2), gal(11, InavWordBuilder(3).put(6, 10, 77), 3))
        assertEquals(NavSatDetail.Partial(3, 4, trusted = false), row(6, 11).detail)
        accept(gal(11, InavWordBuilder(4).put(6, 10, 78), 4))
        assertEquals(NavSatDetail.Partial(1, 4, trusted = false), row(6, 11).detail)
        accept(gal(11, one.put(6, 10, 78), 1), gal(11, two.put(6, 10, 78), 2), gal(11, InavWordBuilder(3).put(6, 10, 78), 3))
        accept(gal(11, InavWordBuilder(5).put(69, 2, 0), 5))
        val detail = row(6, 11).detail as NavSatDetail.Ephemeris
        assertEquals(5440.6 * 5440.6, detail.semiMajorAxisMeters, 1.0)
        assertEquals(56.0, detail.inclinationDeg, 1e-6)
        assertEquals(true, detail.healthy)
        assertEquals(GalileoIono(0.0, 0.0, 0.0), store.snapshot().galileoIono)
    }

    @Test
    fun `almanac pages are remembered`() {
        accept(gps(2, LnavFrame.almanac(5, 17), 5, page = 17), gps(2, LnavFrame.almanac(4, 25), 4, page = 2))
        accept(gps(2, LnavFrame.almanac(4, 57), 4, page = 1))
        assertEquals(2, store.almanacSatellites)
    }

    @Test
    fun `trusting the chip starts at the 20th failing subframe with status passed`() {
        repeat(NavStore.TRUST_AFTER - 1) { accept(clearedClock(status = 1)) }
        assertNull(store.snapshot().gpsWeek)
        assertFalse(store.snapshot().trustChip)

        accept(clearedClock(status = 1))
        val data = store.snapshot()
        assertTrue(data.trustChip)
        assertEquals(2288, data.gpsWeek)
        assertEquals(NavVerdict.TRUSTED, data.recent.first().verdict)
        assertEquals(NavSatDetail.Partial(1, 3, trusted = true), row(1, 9).detail)

        // 自己校验通过一条就退出，不再信任
        accept(gps(9, LnavFrame.clock(240, 5), 1))
        assertFalse(store.snapshot().trustChip)
        assertEquals(NavSatDetail.Partial(1, 3, trusted = false), row(1, 9).detail)
        accept(clearedClock(status = 1))
        assertEquals(NavVerdict.PARITY_FAILED, store.snapshot().recent.first().verdict)
    }

    @Test
    fun `status unknown never enables trusting the chip`() {
        repeat(NavStore.TRUST_AFTER + 5) { accept(clearedClock(status = 0)) }
        val data = store.snapshot()
        assertNull(data.gpsWeek)
        assertTrue(data.recent.all { it.verdict == NavVerdict.PARITY_FAILED })
    }

    @Test
    fun `clear forgets everything`() {
        repeat(NavStore.TRUST_AFTER) { accept(clearedClock(status = 1)) }
        accept(gps(3, LnavFrame.ionoUtc(), 4, page = 18), other(NavTypes.BEIDOU_D1, 23))
        store.clear()
        assertEquals(NavUiData(), store.snapshot())
        assertEquals(0, store.almanacSatellites)
        // 「信任芯片」也从头算
        accept(clearedClock(status = 1))
        assertEquals(NavVerdict.PARITY_FAILED, store.snapshot().recent.single().verdict)
    }

    @Test
    fun `only satellites we can decode count towards complete ephemerides`() {
        accept(gps(3, LnavFrame.ionoUtc(), 4, page = 18), other(NavTypes.BEIDOU_D1, 23))
        assertEquals(2, store.snapshot().satellites.size)
        assertEquals(1, store.snapshot().decodableSatellites)
    }

    @Test
    fun `the satellite list is capped`() {
        for (svid in 1..45) accept(other(NavTypes.BEIDOU_D1, svid))
        val data = store.snapshot()
        assertEquals(NavStore.MAX_ROWS, data.satellites.size)
        assertEquals(0, data.decodableSatellites)
    }
}
