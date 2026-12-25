package dev.toolbox.feature.satpass

import dev.toolbox.core.measure.NO_READING_TEXT
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset

class PassFormatTest {

    private val day = 86_400_000L
    private val now = 1_800_000_000_000L

    @Test
    fun `tle age falls into four bands`() {
        assertEquals(TleAge.FRESH, PassFormat.age(now - 2 * day, now))
        assertEquals(TleAge.FRESH, PassFormat.age(now - 3 * day, now))
        assertEquals(TleAge.AGING, PassFormat.age(now - 3 * day - 1, now))
        assertEquals(TleAge.AGING, PassFormat.age(now - 14 * day, now))
        assertEquals(TleAge.STALE, PassFormat.age(now - 14 * day - 1, now))
        assertEquals(TleAge.STALE, PassFormat.age(now - 90 * day, now))
        assertEquals(TleAge.EXPIRED, PassFormat.age(now - 90 * day - 1, now))
        // 历元稍在未来（时区、手机时钟偏差）照常；30 天以外不算
        assertEquals(TleAge.FRESH, PassFormat.age(now + day, now))
        assertEquals(TleAge.FRESH, PassFormat.age(now + 30 * day, now))
        assertEquals(TleAge.EXPIRED, PassFormat.age(now + 30 * day + 1, now))
    }

    @Test
    fun `age in days rounds down`() {
        assertEquals(0, PassFormat.ageDays(now - day + 1, now))
        assertEquals(5, PassFormat.ageDays(now - 5 * day - 3_600_000L, now))
        assertEquals(-1, PassFormat.ageDays(now + 1, now))
    }

    @Test
    fun `eight compass points`() {
        assertEquals(0, PassFormat.octant(0.0))
        assertEquals(0, PassFormat.octant(359.0))
        assertEquals(0, PassFormat.octant(22.0))
        assertEquals(1, PassFormat.octant(23.0))
        assertEquals(2, PassFormat.octant(90.0))
        assertEquals(4, PassFormat.octant(180.0))
        assertEquals(5, PassFormat.octant(232.0))
        assertEquals(6, PassFormat.octant(270.0))
        assertEquals(7, PassFormat.octant(312.0))
    }

    @Test
    fun `durations round to whole minutes, at least one`() {
        assertEquals(1, PassFormat.durationMinutes(10_000L))
        assertEquals(1, PassFormat.durationMinutes(89_000L))
        assertEquals(2, PassFormat.durationMinutes(91_000L))
        assertEquals(10, PassFormat.durationMinutes(594_000L))
    }

    @Test
    fun `degrees use the true minus and never show minus zero`() {
        assertEquals("312°", PassFormat.degrees(311.6))
        assertEquals("−3°", PassFormat.degrees(-3.2))
        assertEquals("0°", PassFormat.degrees(-0.4))
        assertEquals(NO_READING_TEXT, PassFormat.degrees(null))
        assertEquals(NO_READING_TEXT, PassFormat.degrees(Double.NaN))
        assertEquals(35, PassFormat.wholeDegrees(-34.6))
    }

    @Test
    fun `clock is local hours and minutes`() {
        // 2008-09-21 11:03:25 UTC
        val t = 1_221_995_005_000L
        assertEquals("11:03", PassFormat.clock(t, ZoneOffset.UTC))
        assertEquals("19:03", PassFormat.clock(t, ZoneId.of("Asia/Shanghai")))
        assertEquals(NO_READING_TEXT, PassFormat.clock(null, ZoneOffset.UTC))
    }

    @Test
    fun `countdown rounds seconds up and stops at zero`() {
        assertEquals(Countdown(0, 0, 1), PassFormat.countdown(0L, 1L))
        assertEquals(Countdown(0, 4, 0), PassFormat.countdown(0L, 240_000L))
        assertEquals(Countdown(1, 2, 3), PassFormat.countdown(1_000L, 1_000L + 3_723_000L))
        assertEquals(Countdown(0, 0, 0), PassFormat.countdown(5_000L, 1_000L))
    }

    @Test
    fun `countdown digits drop the hours when there are none`() {
        assertEquals("1:00:24", PassFormat.digits(Countdown(1, 0, 24)))
        assertEquals("47:05:09", PassFormat.digits(Countdown(47, 5, 9)))
        assertEquals("9:42", PassFormat.digits(Countdown(0, 9, 42)))
        assertEquals("0:05", PassFormat.digits(Countdown(0, 0, 5)))
    }

    @Test
    fun `numbers for the elements card`() {
        assertEquals("92.7", PassFormat.minutes(92.68))
        assertEquals("51.64°", PassFormat.inclination(51.6416))
        assertEquals("720", PassFormat.kilometers(719.6))
    }
}
