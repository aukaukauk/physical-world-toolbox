package dev.toolbox.feature.sunmoon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** 太阳主图画什么、大字写什么，月相圆盘的几何。 */
class SunSceneTest {

    private fun at(hour: Int, minute: Int = 0, second: Int = 0): Long = ((hour * 60L + minute) * 60 + second) * 1_000

    private fun day(
        rise: Long? = at(6),
        set: Long? = at(18),
        daylight: Long = at(12),
        kind: DayKind = DayKind.RISES_OR_SETS,
        nextSunrise: Long? = at(30, 1),
        nextSunset: Long? = at(41, 59),
        turns: List<HorizonTurn> = listOfNotNull(rise?.let { HorizonTurn(it, true) }, set?.let { HorizonTurn(it, false) }).sortedBy { it.timeMillis },
    ) = SkyDayReport(
        dayStartMillis = 0,
        dayEndMillis = at(24),
        sun = SunDay(
            kind, rise, set, turns, daylight, noon = at(12), noonAltitudeDeg = 50.0,
            civil = Twilight(null, null), nautical = Twilight(null, null), astronomical = Twilight(null, null),
            goldenMorning = null, goldenEvening = null,
        ),
        sunCurve = AltitudeCurve.EMPTY,
        moon = MoonDay(DayKind.RISES_OR_SETS, null, null),
        nextSunrise = nextSunrise,
        nextSunset = nextSunset,
    )

    @Test
    fun `by day the sun is on the arc and counts down to sunset`() {
        val scene = SunScene.of(day(), at(9), today = true)
        assertEquals(0.25f, scene.arcProgress!!, 1e-6f)
        assertEquals(SunHeadline.UntilSunset(9 * 60), scene.headline)
        // 钟点都舍到分钟：18:00:40 日落、17:58:50 时写 0:02，和看到的两个钟点之差一样
        assertEquals(SunHeadline.UntilSunset(2), SunScene.of(day(set = at(18, 0, 40)), at(17, 58, 50), today = true).headline)
    }

    @Test
    fun `by night the sun is off the arc and counts down to the next sunrise`() {
        val evening = SunScene.of(day(), at(21), today = true)
        assertNull(evening.arcProgress)
        assertEquals(SunHeadline.UntilSunrise(9 * 60 + 1), evening.headline)

        val early = SunScene.of(day(), at(3), today = true)
        assertNull(early.arcProgress)
        assertEquals(SunHeadline.UntilSunrise(3 * 60), early.headline)
    }

    @Test
    fun `other dates show the length of the day instead of a countdown`() {
        val scene = SunScene.of(day(), at(9), today = false)
        assertEquals(0.25f, scene.arcProgress!!, 1e-6f)
        assertEquals(SunHeadline.Daylight(at(12)), scene.headline)
    }

    @Test
    fun `sunset can come before sunrise when the time zone is far from the place`() {
        val d = day(rise = at(20), set = at(8), nextSunrise = at(44), nextSunset = at(32))
        assertTrue(SunScene.isUp(d.sun, at(1)))
        assertFalse(SunScene.isUp(d.sun, at(12)))
        assertTrue(SunScene.isUp(d.sun, at(22)))
        assertEquals(5f / 12, SunScene.of(d, at(1), today = true).arcProgress!!, 1e-6f)
        assertEquals(2f / 12, SunScene.of(d, at(22), today = true).arcProgress!!, 1e-6f)
        assertEquals(SunHeadline.UntilSunset(10 * 60), SunScene.of(d, at(22), today = true).headline)
        assertEquals(SunHeadline.UntilSunrise(8 * 60), SunScene.of(d, at(12), today = true).headline)
    }

    @Test
    fun `a day with two sunsets counts down to the coming one`() {
        // 日落逐日提前、跨过 0 点：0:01 落、3:00 升、23:59 又落
        val turns = listOf(HorizonTurn(at(0, 1), false), HorizonTurn(at(3), true), HorizonTurn(at(23, 59), false))
        val d = day(rise = at(3), set = at(23, 59), daylight = at(21), nextSunrise = at(27, 2), nextSunset = at(47, 57), turns = turns)
        assertTrue(SunScene.isUp(d.sun, 0))
        assertEquals(SunHeadline.UntilSunset(1), SunScene.of(d, 0, today = true).headline)
        assertFalse(SunScene.isUp(d.sun, at(1)))
        assertEquals(SunHeadline.UntilSunrise(2 * 60), SunScene.of(d, at(1), today = true).headline)
        assertEquals(SunHeadline.UntilSunset(11 * 60 + 59), SunScene.of(d, at(12), today = true).headline)
        assertEquals(9f / 21, SunScene.of(d, at(12), today = true).arcProgress!!, 1e-6f)
        assertFalse(SunScene.isUp(d.sun, at(23, 59, 30)))
        assertEquals(SunHeadline.UntilSunrise(3 * 60 + 3), SunScene.of(d, at(23, 59, 30), today = true).headline)
    }

    @Test
    fun `days without sunrise or sunset`() {
        val up = SunScene.of(day(null, null, at(24), DayKind.ALWAYS_UP), at(9), today = true)
        assertNull(up.arcProgress)
        assertEquals(SunHeadline.AlwaysUp, up.headline)

        val down = SunScene.of(day(null, null, 0, DayKind.ALWAYS_DOWN), at(9), today = false)
        assertNull(down.arcProgress)
        assertEquals(SunHeadline.AlwaysDown, down.headline)

        // 极昼的第一天：升起以后不再落下，没有倒计时可写
        val last = SunScene.of(day(rise = at(6), set = null, daylight = at(18), nextSunset = null), at(15), today = true)
        assertEquals(0.5f, last.arcProgress!!, 1e-6f)
        assertEquals(SunHeadline.Daylight(at(18)), last.headline)
    }

    @Test
    fun `day report carries the sunrise and sunset of the following day`() {
        val report = SunMoonModel.dayReport(LocalDate.of(2024, 6, 21), ZoneId.of("Europe/Paris"), 48.8584, 2.2945)
        val next = SunMoonModel.dayReport(LocalDate.of(2024, 6, 22), ZoneId.of("Europe/Paris"), 48.8584, 2.2945)
        assertNotNull(report.nextSunrise)
        assertEquals(next.sun.rise, report.nextSunrise)
        assertEquals(next.sun.set, report.nextSunset)

        val polar = SunMoonModel.dayReport(LocalDate.of(2024, 6, 21), ZoneOffset.UTC, 78.0, 15.0)
        assertNull(polar.nextSunrise)
        assertNull(polar.nextSunset)
    }

    @Test
    fun `lit side follows waxing and hemisphere`() {
        assertTrue(MoonFace.litOnRight(waxing = true, southern = false))
        assertFalse(MoonFace.litOnRight(waxing = false, southern = false))
        assertFalse(MoonFace.litOnRight(waxing = true, southern = true))
        assertTrue(MoonFace.litOnRight(waxing = false, southern = true))
    }

    @Test
    fun `terminator moves from the lit limb to the opposite limb`() {
        assertEquals(1f, MoonFace.terminator(0f, litOnRight = true), 0f)
        assertEquals(0f, MoonFace.terminator(0.5f, litOnRight = true), 0f)
        assertEquals(-1f, MoonFace.terminator(1f, litOnRight = true), 0f)
        assertEquals(0.5f, MoonFace.terminator(0.75f, litOnRight = false), 1e-6f)
        assertEquals(1f, MoonFace.terminator(1.4f, litOnRight = false), 0f)
    }

    @Test
    fun `curve altitude is interpolated between samples`() {
        val curve = AltitudeCurve(floatArrayOf(0f, 0.5f, 1f), floatArrayOf(10f, 30f, 20f))
        assertEquals(20f, curve.altitudeAt(0.25f), 1e-6f)
        assertEquals(30f, curve.altitudeAt(0.5f), 1e-6f)
        assertEquals(20f, curve.altitudeAt(2f), 1e-6f)
        assertEquals(10f, curve.altitudeAt(-1f), 1e-6f)
    }

    @Test
    fun `durations read like a clock`() {
        assertEquals("4:16", SunMoonFormat.hoursClock(at(4, 16)))
        assertEquals("0:05", SunMoonFormat.hoursClock(at(0, 5)))
        assertEquals("24:00", SunMoonFormat.hoursClock(at(24)))
    }
}
