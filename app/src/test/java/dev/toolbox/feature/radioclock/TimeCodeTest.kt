package dev.toolbox.feature.radioclock

import java.time.Instant
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeCodeTest {

    private fun at(iso: String): Long = Instant.parse(iso).epochSecond

    /** 周六，北京时间 14:23，日本时间 15:23，德国、英国是冬令时。 */
    private val t0 = at("2026-12-05T06:23:00Z")

    @Test
    fun `jjy encodes the current minute in japan time`() {
        assertEquals("M01000011M000100101M001100011M100100110M000100110M110000000M", TimeCode.symbols(TimeStation.JJY40, t0))
        assertEquals(TimeCode.symbols(TimeStation.JJY40, t0), TimeCode.symbols(TimeStation.JJY60, t0))
    }

    @Test
    fun `wwvb encodes the current minute in utc`() {
        assertEquals("M01000011M000000110M001100011M100100101M000000010M011000000M", TimeCode.symbols(TimeStation.WWVB, t0))
    }

    @Test
    fun `dcf77 encodes the next minute in berlin time`() {
        assertEquals("00000000000000000010100100100111000110100001101001011001001-", TimeCode.symbols(TimeStation.DCF77, t0))
    }

    @Test
    fun `msf encodes the next minute in london time`() {
        assertEquals("M00000000000000000010011010010000101110000110010010001133310", TimeCode.symbols(TimeStation.MSF, t0))
    }

    @Test
    fun `bpc sends three twenty second frames of the current minute`() {
        assertEquals("S0002113123011301221S1002113122011301221S2002113122011301221", TimeCode.symbols(TimeStation.BPC, t0))
    }

    @Test
    fun `a minute start inside the minute is floored to the minute`() {
        assertEquals(TimeCode.symbols(TimeStation.BPC, t0), TimeCode.symbols(TimeStation.BPC, t0 + 37))
    }

    @Test
    fun `next minute crosses the hour in summer time`() {
        val t = at("2027-07-01T15:59:00Z")
        assertEquals("00000000000000000100100000000000110010000000111100111001001-", TimeCode.symbols(TimeStation.DCF77, t))
        assertEquals("M00000000000000000010011100111000001100010111000000001331330", TimeCode.symbols(TimeStation.MSF, t))
    }

    @Test
    fun `wwvb on the day us summer time starts`() {
        assertEquals(
            "M00000000M000100010M000000111M001100101M000000010M011100010M",
            TimeCode.symbols(TimeStation.WWVB, at("2027-03-14T12:00:00Z")),
        )
    }

    @Test
    fun `wwvb summer time bits on the day it ends and in the middle of summer`() {
        val end = TimeCode.symbols(TimeStation.WWVB, at("2027-11-07T12:00:00Z"))
        assertEquals('0', end[57])
        assertEquals('1', end[58])
        val summer = TimeCode.symbols(TimeStation.WWVB, at("2027-07-01T00:00:00Z"))
        assertEquals('1', summer[57])
        assertEquals('1', summer[58])
    }

    @Test
    fun `european summer time change is announced in the hour before`() {
        val t = at("2027-03-28T00:30:00Z")
        val dcf = TimeCode.symbols(TimeStation.DCF77, t)
        assertEquals('1', dcf[16])
        assertEquals('0', dcf[17])
        assertEquals('1', dcf[18])
        assertEquals("00000000000000001010110001101100000100010111111000111001001-", dcf)
        val msf = TimeCode.symbols(TimeStation.MSF, t)
        assertEquals('3', msf[53])
        assertEquals("M00000000000000000010011100011101000000000000011000103333110", msf)
    }

    @Test
    fun `jjy last minute of a leap year`() {
        assertEquals(
            "M10101001M001000011M001100110M011000100M000101000M000000000M",
            TimeCode.symbols(TimeStation.JJY40, at("2028-12-31T14:59:00Z")),
        )
    }

    @Test
    fun `bpc midnight and noon use the twelve hour clock with an afternoon flag`() {
        assertEquals("S0000000120011301221", TimeCode.symbols(TimeStation.BPC, at("2026-12-04T16:00:00Z")).take(20))
        assertEquals("S0000000122011301221", TimeCode.symbols(TimeStation.BPC, at("2026-12-05T04:00:00Z")).take(20))
    }

    @Test
    fun `bpc parity bits make the bit counts even`() {
        val random = Random(22)
        repeat(100) {
            val minute = at("2026-01-01T00:00:00Z") + random.nextLong(0, 3_000_000L) * 60
            val s = TimeCode.symbols(TimeStation.BPC, minute)
            for (frame in 0..2) {
                val d = IntArray(20) { i -> if (i == 0) 0 else s[frame * 20 + i] - '0' }
                val first = (1..9).sumOf { Integer.bitCount(d[it]) } + (d[10] and 1)
                val second = (11..18).sumOf { Integer.bitCount(d[it]) } + (d[19] and 1)
                assertEquals("帧 $frame @ $minute 前半", 0, first % 2)
                assertEquals("帧 $frame @ $minute 后半", 0, second % 2)
            }
        }
    }

    @Test
    fun `every station sends sixty symbols from its own alphabet`() {
        val allowed = mapOf(
            TimeStation.JJY40 to "01M",
            TimeStation.JJY60 to "01M",
            TimeStation.WWVB to "01M",
            TimeStation.DCF77 to "01-",
            TimeStation.MSF to "M0123",
            TimeStation.BPC to "S0123",
        )
        val random = Random(7)
        for (station in TimeStation.entries) {
            repeat(50) {
                val s = TimeCode.symbols(station, random.nextLong(1_500_000_000L, 4_000_000_000L))
                assertEquals(60, s.length)
                assertTrue("$station: $s", s.all { it in allowed.getValue(station) })
            }
        }
    }

    @Test
    fun `masks lower the slots of each symbol`() {
        fun slots(vararg k: Int) = k.fold(0) { m, i -> m or (1 shl i) }
        assertEquals(slots(8, 9), TimeCode.mask(TimeStation.JJY40, '0'))
        assertEquals(slots(5, 6, 7, 8, 9), TimeCode.mask(TimeStation.JJY60, '1'))
        assertEquals(slots(2, 3, 4, 5, 6, 7, 8, 9), TimeCode.mask(TimeStation.JJY40, 'M'))
        assertEquals(slots(0, 1), TimeCode.mask(TimeStation.WWVB, '0'))
        assertEquals(slots(0, 1, 2, 3, 4), TimeCode.mask(TimeStation.WWVB, '1'))
        assertEquals(slots(0, 1, 2, 3, 4, 5, 6, 7), TimeCode.mask(TimeStation.WWVB, 'M'))
        assertEquals(slots(0), TimeCode.mask(TimeStation.DCF77, '0'))
        assertEquals(slots(0, 1), TimeCode.mask(TimeStation.DCF77, '1'))
        assertEquals(0, TimeCode.mask(TimeStation.DCF77, '-'))
        assertEquals(slots(0, 1, 2, 3, 4), TimeCode.mask(TimeStation.MSF, 'M'))
        assertEquals(slots(0), TimeCode.mask(TimeStation.MSF, '0'))
        assertEquals(slots(0, 1), TimeCode.mask(TimeStation.MSF, '1'))
        assertEquals(slots(0, 2), TimeCode.mask(TimeStation.MSF, '2'))
        assertEquals(slots(0, 1, 2), TimeCode.mask(TimeStation.MSF, '3'))
        assertEquals(0, TimeCode.mask(TimeStation.BPC, 'S'))
        assertEquals(slots(0), TimeCode.mask(TimeStation.BPC, '0'))
        assertEquals(slots(0, 1), TimeCode.mask(TimeStation.BPC, '1'))
        assertEquals(slots(0, 1, 2), TimeCode.mask(TimeStation.BPC, '2'))
        assertEquals(slots(0, 1, 2, 3), TimeCode.mask(TimeStation.BPC, '3'))
    }

    @Test
    fun `schedule covers the requested minutes and matches minute by minute`() {
        for (station in TimeStation.entries) {
            val schedule = TimeCode.schedule(station, t0 + 12, minutes = 5)
            assertEquals(t0, schedule.baseEpochSecond)
            assertEquals(300, schedule.seconds)
            for (m in 0 until 5) {
                val expected = TimeCode.masks(station, t0 + m * 60L)
                val actual = IntArray(60) { schedule.maskAt(t0 + m * 60L + it) }
                assertArrayEquals("$station 第 $m 分", expected, actual)
            }
            assertEquals(TimeCode.ALL_LOWERED, schedule.maskAt(t0 - 1))
            assertEquals(TimeCode.ALL_LOWERED, schedule.maskAt(t0 + 300))
        }
        assertEquals(TimeCode.SCHEDULE_MINUTES * 60, TimeCode.schedule(TimeStation.BPC, t0).seconds)
    }

    @Test
    fun `empty schedule is silent everywhere`() {
        assertEquals(TimeCode.ALL_LOWERED, TimeCodeSchedule.EMPTY.maskAt(t0))
        assertEquals(TimeCode.ALL_LOWERED, TimeCodeSchedule.EMPTY.maskAt(0))
    }

    @Test
    fun `audio frequencies are odd fractions of the carrier`() {
        val expected = mapOf(
            TimeStation.BPC to (13_700.0 to 9_785.7),
            TimeStation.JJY40 to (13_333.3 to 8_000.0),
            TimeStation.JJY60 to (20_000.0 to 12_000.0),
            TimeStation.WWVB to (20_000.0 to 12_000.0),
            TimeStation.DCF77 to (15_500.0 to 11_071.4),
            TimeStation.MSF to (20_000.0 to 12_000.0),
        )
        for ((station, hz) in expected) {
            assertEquals("$station 默认", hz.first, station.audioHz(false), 0.1)
            assertEquals("$station 另一档", hz.second, station.audioHz(true), 0.1)
            assertTrue(station.audioHz(false) < 24_000.0)
        }
    }

    @Test
    fun `offset labels follow each station's rules`() {
        val winter = at("2026-12-05T06:23:00Z")
        val summer = at("2027-07-01T12:00:00Z")
        assertEquals("UTC+1", TimeStation.DCF77.offsetLabel(winter))
        assertEquals("UTC+2", TimeStation.DCF77.offsetLabel(summer))
        assertEquals("UTC", TimeStation.MSF.offsetLabel(winter))
        assertEquals("UTC+1", TimeStation.MSF.offsetLabel(summer))
        assertEquals("UTC+8", TimeStation.BPC.offsetLabel(winter))
        assertEquals("UTC+8", TimeStation.BPC.offsetLabel(summer))
        assertEquals("UTC+9", TimeStation.JJY40.offsetLabel(summer))
        assertEquals("UTC", TimeStation.WWVB.offsetLabel(summer))
    }
}
