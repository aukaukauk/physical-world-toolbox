package dev.toolbox.feature.sunmoon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** 日期、时区换算和数字格式。 */
class SunMoonModelTest {

    private val newYork = ZoneId.of("America/New_York")
    private val shanghai = ZoneId.of("Asia/Shanghai")

    @Test
    fun momentKeepsTheClockTimeWhenChangingDate() {
        val base = ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, shanghai).toInstant().toEpochMilli()
        assertEquals(ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, shanghai), SunMoonModel.moment(base, 0, shanghai))
        assertEquals(ZonedDateTime.of(2024, 6, 24, 15, 30, 0, 0, shanghai), SunMoonModel.moment(base, 3, shanghai))
        assertEquals(ZonedDateTime.of(2023, 6, 21, 15, 30, 0, 0, shanghai), SunMoonModel.moment(base, -366, shanghai))
    }

    @Test
    fun momentSkipsTheDaylightSavingGap() {
        // 2024-03-10 02:30 在纽约不存在（2 点直接跳到 3 点）：顺延到 03:30 夏令时
        val base = ZonedDateTime.of(2024, 3, 9, 2, 30, 0, 0, newYork).toInstant().toEpochMilli()
        val m = SunMoonModel.moment(base, 1, newYork)
        assertEquals(LocalDateTime.of(2024, 3, 10, 3, 30), m.toLocalDateTime())
        assertEquals(ZoneOffset.ofHours(-4), m.offset)
    }

    @Test
    fun dayBoundsFollowDaylightSaving() {
        fun hours(date: LocalDate): Long {
            val (start, end) = SunMoonModel.dayBounds(date, newYork)
            return (end - start) / 3_600_000
        }
        assertEquals(23, hours(LocalDate.of(2024, 3, 10)))
        assertEquals(25, hours(LocalDate.of(2024, 11, 3)))
        assertEquals(24, hours(LocalDate.of(2024, 6, 21)))
    }

    @Test
    fun skyMomentPhaseBookkeeping() {
        // 2024-06-21 0h UT：下一次满月 06-22 01:08 UT（USNO），月龄在 14–15 天之间，下一次新月在满月之后
        val t = ZonedDateTime.of(2024, 6, 21, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val m = SunMoonModel.skyMoment(t, 39.9042, 116.4074)
        val fullExpected = ZonedDateTime.of(2024, 6, 22, 1, 8, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertTrue(kotlin.math.abs(m.nextFullMillis - fullExpected) <= 60_000)
        assertTrue(m.moonAgeDays in 14.0..15.0)
        assertTrue(m.nextNewMillis > m.nextFullMillis)
        assertEquals(MoonPhase.WAXING_GIBBOUS, m.moonPhase)
    }

    @Test
    fun dayFractionPlacesTheMarker() {
        val date = LocalDate.of(2024, 6, 21)
        val day = SunMoonModel.dayReport(date, shanghai, 39.9042, 116.4074)
        val state = SunMoonUiState(
            place = PlaceState.Located(39.9042, 116.4074, null),
            moment = ZonedDateTime.of(2024, 6, 21, 18, 0, 0, 0, shanghai),
            day = day,
        )
        assertEquals(0.75f, state.dayFraction!!, 1e-6f)
        assertNull(SunMoonUiState().dayFraction)
    }

    @Test
    fun formatting() {
        assertEquals("214°", SunMoonFormat.degrees(213.6))
        assertEquals("−12°", SunMoonFormat.degrees(-12.4))
        assertEquals("0°", SunMoonFormat.degrees(-0.4))
        assertEquals("—", SunMoonFormat.degrees(Double.NaN))
        assertEquals("—", SunMoonFormat.clock(null, shanghai))
        val t = ZonedDateTime.of(2024, 6, 21, 4, 46, 2, 0, shanghai).toInstant().toEpochMilli()
        assertEquals("04:46", SunMoonFormat.clock(t, shanghai))
        assertEquals("04:46–05:46", SunMoonFormat.window(TimeWindow(t, t + 3_600_000), shanghai))
        assertEquals("—", SunMoonFormat.window(null, shanghai))
        assertEquals(15 to 0, SunMoonFormat.hoursMinutes(54_022_000))
        assertEquals(14 to 25, SunMoonFormat.hoursMinutes(51_883_000))
        assertEquals(68, SunMoonFormat.percent(0.6786))
        assertEquals(100, SunMoonFormat.percent(1.2))
        assertEquals("14.5", SunMoonFormat.oneDecimal(14.47))
        assertEquals("33.9", SunMoonFormat.coordinate(-33.8688))
        assertEquals("384,400", SunMoonFormat.kilometers(384_400.4))
        assertEquals("UTC+08:00", SunMoonFormat.utcOffset(ZoneOffset.ofHours(8)))
        assertEquals("UTC−03:30", SunMoonFormat.utcOffset(ZoneOffset.ofHoursMinutes(-3, -30)))
        assertEquals("UTC", SunMoonFormat.utcOffset(ZoneOffset.UTC))
    }
}
