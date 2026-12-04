package dev.toolbox.feature.sunmoon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

/**
 * 一天里的升落、晨昏、正午和某一时刻的方位高度，对照公开的参考值：
 *
 * - 太阳升落、晨昏、正午：sunrise-sunset.org（精确到秒）；
 * - 月出月落、极地的整天不升不落：美国海军天文台（USNO）的单日升落表（整分钟）；
 * - 方位、高度：USNO 的逐时高度方位表（0.1°）。
 *
 * 容差：时刻 ±1 分钟；高度 ±0.15°、方位 ±0.2°（参考值本身只到 0.1°）。
 */
class SkyDayTest {

    private class Place(val latitude: Double, val longitude: Double, val zone: ZoneId)

    private val beijing = Place(39.9042, 116.4074, ZoneId.of("Asia/Shanghai"))
    private val sydney = Place(-33.8688, 151.2093, ZoneId.of("Australia/Sydney"))
    private val newYork = Place(40.7128, -74.0060, ZoneId.of("America/New_York"))
    private val tromso = Place(69.6492, 18.9553, ZoneId.of("Europe/Oslo"))

    private fun report(place: Place, date: LocalDate) =
        SunMoonModel.dayReport(date, place.zone, place.latitude, place.longitude)

    private fun millis(place: Place, date: LocalDate, time: String) =
        date.atTime(LocalTime.parse(time)).atZone(place.zone).toInstant().toEpochMilli()

    private fun assertAt(what: String, place: Place, date: LocalDate, expected: String, actual: Long?, toleranceSeconds: Long = 60) {
        assertNotNull("$what 没有算出来", actual)
        val diff = (actual!! - millis(place, date, expected)) / 1000
        assertTrue("$what 相差 $diff 秒", abs(diff) <= toleranceSeconds)
    }

    @Test
    fun beijingSummerSolstice() {
        val date = LocalDate.of(2024, 6, 21)
        val r = report(beijing, date)
        val sun = r.sun
        assertEquals(DayKind.RISES_OR_SETS, sun.kind)
        assertAt("日出", beijing, date, "04:46:02", sun.rise)
        assertAt("日落", beijing, date, "19:46:25", sun.set)
        assertAt("正午", beijing, date, "12:16:13", sun.noon)
        assertAt("民用晨光始", beijing, date, "04:13:18", sun.civil.dawn)
        assertAt("民用昏影终", beijing, date, "20:19:09", sun.civil.dusk)
        assertAt("航海晨光始", beijing, date, "03:31:40", sun.nautical.dawn)
        assertAt("航海昏影终", beijing, date, "21:00:47", sun.nautical.dusk)
        assertAt("天文晨光始", beijing, date, "02:43:07", sun.astronomical.dawn)
        assertAt("天文昏影终", beijing, date, "21:49:20", sun.astronomical.dusk)
        // 白天时长 54023 秒
        assertEquals(54_023.0, sun.daylightMillis / 1000.0, 60.0)
        // 正午高度 = 90° − (纬度 − 赤纬 23.44°)，加上 0.005° 的折射
        assertEquals(73.54, sun.noonAltitudeDeg!!, 0.02)

        assertEquals(DayKind.RISES_OR_SETS, r.moon.kind)
        assertAt("月落", beijing, date, "03:26", r.moon.set)
        assertAt("月出", beijing, date, "19:31", r.moon.rise)
    }

    /** 南半球夏天（悉尼夏令时 UTC+11）。月亮这一天只落不升。 */
    @Test
    fun sydneyDecember() {
        val date = LocalDate.of(2024, 12, 21)
        val r = report(sydney, date)
        assertAt("日出", sydney, date, "05:40:54", r.sun.rise)
        assertAt("日落", sydney, date, "20:05:37", r.sun.set)
        assertAt("正午", sydney, date, "12:53:15", r.sun.noon)
        assertAt("民用晨光始", sydney, date, "05:11:51", r.sun.civil.dawn)
        assertAt("民用昏影终", sydney, date, "20:34:39", r.sun.civil.dusk)
        assertAt("航海晨光始", sydney, date, "04:35:58", r.sun.nautical.dawn)
        assertAt("航海昏影终", sydney, date, "21:10:33", r.sun.nautical.dusk)
        assertAt("天文晨光始", sydney, date, "03:56:39", r.sun.astronomical.dawn)
        assertAt("天文昏影终", sydney, date, "21:49:52", r.sun.astronomical.dusk)
        assertEquals(51_883.0, r.sun.daylightMillis / 1000.0, 60.0)

        assertEquals(DayKind.RISES_OR_SETS, r.moon.kind)
        assertAt("月落", sydney, date, "11:10", r.moon.set)
        assertNull("这天没有月出", r.moon.rise)
    }

    /** 西经、夏令时（UTC−4）。 */
    @Test
    fun newYorkMarch() {
        val date = LocalDate.of(2025, 3, 15)
        val r = report(newYork, date)
        assertAt("日出", newYork, date, "07:06:38", r.sun.rise)
        assertAt("日落", newYork, date, "19:02:57", r.sun.set)
        assertAt("正午", newYork, date, "13:04:47", r.sun.noon)
        assertAt("民用晨光始", newYork, date, "06:39:28", r.sun.civil.dawn)
        assertAt("民用昏影终", newYork, date, "19:30:07", r.sun.civil.dusk)
        assertAt("航海晨光始", newYork, date, "06:07:39", r.sun.nautical.dawn)
        assertAt("航海昏影终", newYork, date, "20:01:56", r.sun.nautical.dusk)
        assertAt("天文晨光始", newYork, date, "05:35:24", r.sun.astronomical.dawn)
        assertAt("天文昏影终", newYork, date, "20:34:11", r.sun.astronomical.dusk)

        assertAt("月落", newYork, date, "07:37", r.moon.set)
        assertAt("月出", newYork, date, "20:38", r.moon.rise)
    }

    /** 极昼：太阳整天在地平线上，也整夜不暗到民用晨昏；月亮这天整天在地平线下。 */
    @Test
    fun tromsoMidnightSun() {
        val r = report(tromso, LocalDate.of(2024, 6, 21))
        assertEquals(DayKind.ALWAYS_UP, r.sun.kind)
        assertNull(r.sun.rise)
        assertNull(r.sun.set)
        assertNull(r.sun.civil.dawn)
        assertNull(r.sun.civil.dusk)
        assertNull(r.sun.astronomical.dawn)
        assertEquals(24 * 3_600_000L, r.sun.daylightMillis)
        assertAt("正午", tromso, LocalDate.of(2024, 6, 21), "12:46", r.sun.noon)
        assertEquals(DayKind.ALWAYS_DOWN, r.moon.kind)
        assertNull(r.moon.rise)
        assertNull(r.moon.set)
    }

    /** 极夜：太阳整天不升，但中午前后有几小时民用晨昏。 */
    @Test
    fun tromsoPolarNight() {
        val date = LocalDate.of(2024, 12, 21)
        val r = report(tromso, date)
        assertEquals(DayKind.ALWAYS_DOWN, r.sun.kind)
        assertNull(r.sun.rise)
        assertNull(r.sun.set)
        assertEquals(0L, r.sun.daylightMillis)
        assertAt("民用晨光始", tromso, date, "09:32", r.sun.civil.dawn)
        assertAt("民用昏影终", tromso, date, "13:53", r.sun.civil.dusk)
        // 太阳整天低于 6°，早上和傍晚的黄金时刻是同一段（−4° 以上的那几个小时）
        assertNotNull(r.sun.goldenMorning)
        assertEquals(r.sun.goldenMorning, r.sun.goldenEvening)

        assertAt("月落", tromso, date, "12:10", r.moon.set)
        assertAt("月出", tromso, date, "22:04", r.moon.rise)
    }

    /** 黄金时刻的两端正好是太阳几何高度 −4° 和 +6°，早上那段包含日出、傍晚那段包含日落。 */
    @Test
    fun goldenHoursBracketSunriseAndSunset() {
        val date = LocalDate.of(2024, 6, 21)
        val sun = report(beijing, date).sun
        val morning = sun.goldenMorning!!
        val evening = sun.goldenEvening!!
        fun alt(t: Long) = SkyDays.sunHorizontal(t, beijing.latitude, beijing.longitude).altitudeDeg
        assertEquals(-4.0, alt(morning.startMillis), 0.01)
        assertEquals(6.0, alt(morning.endMillis), 0.01)
        assertEquals(6.0, alt(evening.startMillis), 0.01)
        assertEquals(-4.0, alt(evening.endMillis), 0.01)
        assertTrue(sun.rise!! in morning.startMillis..morning.endMillis)
        assertTrue(sun.set!! in evening.startMillis..evening.endMillis)
    }

    /**
     * 手机时区和所在地对不上（北京的位置、手机设成洛杉矶时间）：北京的傍晚落在洛杉矶时间的凌晨，
     * 仍要按太阳的升降分出早上和傍晚的黄金时刻，而不是按钟点。
     */
    @Test
    fun goldenHoursFollowTheSunNotTheClock() {
        val place = Place(beijing.latitude, beijing.longitude, ZoneId.of("America/Los_Angeles"))
        val sun = report(place, LocalDate.of(2024, 12, 3)).sun
        val morning = sun.goldenMorning!!
        val evening = sun.goldenEvening!!
        assertTrue(sun.rise!! in morning.startMillis..morning.endMillis)
        assertTrue(sun.set!! in evening.startMillis..evening.endMillis)
        // 这一天（洛杉矶时间）里，傍晚那段反而在前
        assertTrue(evening.endMillis < morning.startMillis)
    }

    /** USNO 逐时高度方位表：北京 2024-06-21。 */
    @Test
    fun positionsMatchUsnoTables() {
        val date = LocalDate.of(2024, 6, 21)
        val sunRows = listOf(
            "05:00" to (1.8 to 60.2),
            "06:00" to (11.9 to 69.3),
            "12:00" to (73.2 to 167.0),
            "17:00" to (29.1 to 277.4),
            "19:00" to (7.1 to 294.8),
        )
        for ((time, ref) in sunRows) {
            val p = SkyDays.sunNow(millis(beijing, date, time), beijing.latitude, beijing.longitude)
            assertEquals("太阳 $time 高度", ref.first, p.altitudeDeg, 0.15)
            assertEquals("太阳 $time 方位", ref.second, p.azimuthDeg, 0.2)
        }
        val moonRows = listOf(
            "00:00" to (21.1 to 194.6),
            "02:00" to (10.9 to 219.3),
            "03:00" to (3.2 to 229.6),
            "20:00" to (3.5 to 132.5),
            "21:00" to (10.8 to 143.0),
            "22:00" to (16.5 to 154.7),
            "23:00" to (20.0 to 167.6),
        )
        for ((time, ref) in moonRows) {
            val p = SkyDays.moonNow(millis(beijing, date, time), beijing.latitude, beijing.longitude).position
            assertEquals("月亮 $time 高度", ref.first, p.altitudeDeg, 0.15)
            assertEquals("月亮 $time 方位", ref.second, p.azimuthDeg, 0.2)
        }
        // 同一张表的照亮比例：0 点 0.98，23 点 1.00（两位小数）
        assertEquals(0.98, SkyDays.moonNow(millis(beijing, date, "00:00"), beijing.latitude, beijing.longitude).illumination.fraction, 0.01)
        assertEquals(1.00, SkyDays.moonNow(millis(beijing, date, "23:00"), beijing.latitude, beijing.longitude).illumination.fraction, 0.01)
    }

    @Test
    fun altitudeCurveCoversTheWholeDay() {
        val r = report(beijing, LocalDate.of(2024, 6, 21))
        val curve = r.sunCurve
        assertEquals(0f, curve.fractions.first(), 0f)
        assertEquals(1f, curve.fractions.last(), 0f)
        // 每 10 分钟一个点
        assertEquals(24 * 6 + 1, curve.size)
        val noonIndex = curve.altitudes.indices.maxBy { curve.altitudes[it] }
        assertEquals(12.27f / 24f, curve.fractions[noonIndex], 0.01f)
    }
}
