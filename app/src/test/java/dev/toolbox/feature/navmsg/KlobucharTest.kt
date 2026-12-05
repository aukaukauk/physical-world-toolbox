package dev.toolbox.feature.navmsg

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class KlobucharTest {

    private val alpha = listOf(1.1176e-8, 7.4506e-9, -5.9605e-8, -5.9605e-8)
    private val beta = listOf(9.0112e4, 0.0, -1.9661e5, -6.5536e4)

    @Test
    fun `zenith delay over beijing in the afternoon and at night`() {
        assertEquals(4.676, Klobuchar.zenithDelayMeters(alpha, beta, 40.0, 116.0, 21_600.0), 0.005)
        assertEquals(1.499, Klobuchar.zenithDelayMeters(alpha, beta, 40.0, 116.0, 0.0), 0.005)
    }

    @Test
    fun `night time floor is 5 ns`() {
        assertEquals(5e-9, Klobuchar.zenithDelaySeconds(alpha, beta, 40.0, 116.0, 0.0), 1e-15)
    }

    @Test
    fun `reference week and seconds of day come from unix time`() {
        val millis = Instant.parse("2023-11-15T12:00:00Z").toEpochMilli()
        // 2023-11-15 是第 2288 周的周三
        assertEquals(2288, GpsCalendar.referenceWeek(millis))
        assertEquals(43_218.0, GpsCalendar.gpsSecondsOfDay(millis), 1e-9)
    }

    @Test
    fun `truncated weeks resolve to the nearest full week`() {
        assertEquals(2288, GpsCalendar.fullWeek(240, 10, 2288))
        assertEquals(2300, GpsCalendar.fullWeek(2300 % 256, 8, 2288))
        // 刚绕回：参考周 2303、电文里是下一周 0（= 2304）
        assertEquals(2304, GpsCalendar.fullWeek(2304 % 1024, 10, 2303))
    }

    @Test
    fun `leap second day is the utc date of day dn in that week`() {
        // 2016-12-31（周六）末尾的那次闰秒：GPS 第 1929 周第 7 天
        assertEquals("2016-12-31", NavFormat.date(GpsCalendar.leapEpochDay(1929, 7)))
        assertEquals("2016-12-25", NavFormat.date(GpsCalendar.leapEpochDay(1929, 1)))
    }
}
