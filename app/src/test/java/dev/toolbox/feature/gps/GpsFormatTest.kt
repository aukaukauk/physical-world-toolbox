package dev.toolbox.feature.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GpsFormatTest {

    @Test
    fun `accuracy has one decimal below ten meters`() {
        assertEquals("3.2", GpsFormat.accuracy(3.24f))
        assertEquals("9.9", GpsFormat.accuracy(9.94f))
        assertEquals("13", GpsFormat.accuracy(12.6f))
        assertNull(GpsFormat.accuracy(-1f))
        assertNull(GpsFormat.accuracy(Float.NaN))
    }

    @Test
    fun `altitude uses a real minus sign and drops it for zero`() {
        assertEquals("52.4", GpsFormat.altitude(52.44))
        assertEquals("−3.0", GpsFormat.altitude(-3.04))
        assertEquals("0.0", GpsFormat.altitude(-0.04))
        assertNull(GpsFormat.altitude(Double.NaN))
    }

    @Test
    fun `bearing wraps into 0 to 359`() {
        assertEquals("87°", GpsFormat.bearing(87.4f))
        assertEquals("0°", GpsFormat.bearing(359.6f))
        assertEquals("359°", GpsFormat.bearing(-1f))
        assertNull(GpsFormat.bearing(Float.NaN))
    }

    @Test
    fun `fix time is shown in utc`() {
        assertEquals("13:54:00", GpsFormat.utcTime(1_764_770_040_000L))
        assertNull(GpsFormat.utcTime(0L))
    }

    @Test
    fun `time to first fix in seconds`() {
        assertEquals("4.2", GpsFormat.seconds(4_200_000_000L))
        assertEquals("0.0", GpsFormat.seconds(0L))
        assertEquals("123", GpsFormat.seconds(123_400_000_000L))
        assertNull(GpsFormat.seconds(-1L))
    }

    @Test
    fun `signal counts as lost after five seconds without a fix`() {
        assertEquals(0, GpsLogic.lostSeconds(0L, 4_900_000_000L))
        assertEquals(5, GpsLogic.lostSeconds(0L, 5_000_000_000L))
        assertEquals(12, GpsLogic.lostSeconds(1_000_000_000L, 13_500_000_000L))
    }

    @Test
    fun `fixes from before the request do not count as the first fix`() {
        val start = 100_000_000_000L
        assertEquals(4_200_000_000L, GpsLogic.timeToFirstFix(start + 4_200_000_000L, start))
        assertEquals(0L, GpsLogic.timeToFirstFix(start, start))
        // 共享流重放的、别的页面刚拿到的结果：不算，不能显示成 0.0 秒
        assertNull(GpsLogic.timeToFirstFix(start - 300_000_000L, start))
    }
}
