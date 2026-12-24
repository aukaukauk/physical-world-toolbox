package dev.toolbox.feature.altitude

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PressureTrendTest {

    private val second = 1_000_000_000L

    @Test
    fun `readings are averaged into ten second buckets`() {
        val trend = PressureTrend()
        for (s in 0 until 25) trend.add(s * second, if (s % 2 == 0) 1000f else 1002f)
        val snap = trend.snapshot()
        // 两段已经结束（各放在段中间），加上正在累积的一段（放在最新读数的时间）
        assertArrayEquals(longArrayOf(5_000, 15_000, 24_000), snap.times)
        assertEquals(1001f, snap.values[0], 1e-4f)
        assertEquals(1001f, snap.values[1], 1e-4f)
        // 20–24 s：1000、1002、1000、1002、1000
        assertEquals(1000.8f, snap.values[2], 1e-4f)
        assertEquals(19_000L, snap.spanMillis)
    }

    @Test
    fun `a gap breaks the curve with a NaN point`() {
        val trend = PressureTrend()
        for (s in 0..5) trend.add(s * second, 1000f)
        trend.add(60 * second, 999f)
        val snap = trend.snapshot()
        assertEquals(3, snap.size)
        assertEquals(1000f, snap.values[0], 0f)
        assertTrue(snap.values[1].isNaN())
        assertEquals(999f, snap.values[2], 0f)
    }

    @Test
    fun `time going backwards clears the trend`() {
        val trend = PressureTrend()
        for (s in 100..130) trend.add(s * second, 1000f)
        trend.add(5 * second, 990f)
        val snap = trend.snapshot()
        assertEquals(1, snap.size)
        assertEquals(990f, snap.values[0], 0f)
    }

    @Test
    fun `only the newest points are kept`() {
        val trend = PressureTrend(bucketNanos = second, maxPoints = 5)
        for (s in 0 until 20) trend.add(s * second, 1000f + s)
        val snap = trend.snapshot()
        assertEquals(6, snap.size) // 5 段 + 正在累积的一段
        assertEquals(1019f, snap.values.last(), 0f)
        assertEquals(1014f, snap.values.first(), 0f)
    }

    @Test
    fun `invalid readings are ignored`() {
        val trend = PressureTrend()
        assertFalse(trend.add(0L, Float.NaN))
        assertFalse(trend.add(0L, 0f))
        assertFalse(trend.add(0L, -3f))
        assertTrue(trend.snapshot().isEmpty)
        assertTrue(trend.add(0L, 1000f))
        trend.clear()
        assertTrue(trend.snapshot().isEmpty)
    }

    @Test
    fun `change is newest minus oldest within the window`() {
        val snap = TrendSnapshot(
            longArrayOf(0L, 600_000L, 900_000L, 1_200_000L),
            floatArrayOf(1000f, 1001f, Float.NaN, 1002f),
        )
        assertEquals(2f to 1_200_000L, PressureTrend.change(snap, 3_600_000L))
        assertEquals(1f to 600_000L, PressureTrend.change(snap, 600_000L))
        // 窗口里只有最新一个有效点
        assertNull(PressureTrend.change(snap, 100_000L))
        assertNull(PressureTrend.change(TrendSnapshot.EMPTY, 3_600_000L))
    }

    // ── 时间窗、输入 ──

    @Test
    fun `trend window grows with the recorded span`() {
        assertEquals(TrendWindow.MIN_1, TrendWindow.forSpan(0L))
        assertEquals(TrendWindow.MIN_3, TrendWindow.forSpan(61_000L))
        assertEquals(TrendWindow.MIN_10, TrendWindow.forSpan(10 * 60_000L))
        assertEquals(TrendWindow.MIN_30, TrendWindow.forSpan(10 * 60_000L + 1))
        assertEquals(TrendWindow.HOUR_3, TrendWindow.forSpan(2 * 3_600_000L))
        assertEquals(TrendWindow.HOUR_6, TrendWindow.forSpan(7 * 3_600_000L))
    }

    @Test
    fun `known altitude input`() {
        assertEquals(-12.5, AltitudeLogic.parseAltitude("−12.5")!!, 0.0)
        assertEquals(1520.0, AltitudeLogic.parseAltitude(" 1520 ")!!, 0.0)
        assertNull(AltitudeLogic.parseAltitude(""))
        assertNull(AltitudeLogic.parseAltitude("-"))
        assertNull(AltitudeLogic.parseAltitude("."))
        assertEquals("12.34", AltitudeLogic.sanitizeAltitudeInput("1a2.3.4"))
        assertEquals("-5", AltitudeLogic.sanitizeAltitudeInput("--5"))
        assertEquals("-3", AltitudeLogic.sanitizeAltitudeInput("−3"))
        assertEquals("5", AltitudeLogic.sanitizeAltitudeInput("5-"))
        assertEquals("1234567", AltitudeLogic.sanitizeAltitudeInput("123456789"))
        assertTrue(AltitudeLogic.isPlausibleAltitude(-500.0))
        assertTrue(AltitudeLogic.isPlausibleAltitude(8849.0))
        assertFalse(AltitudeLogic.isPlausibleAltitude(9000.1))
        assertFalse(AltitudeLogic.isPlausibleAltitude(Double.NaN))
    }

    @Test
    fun `median of gnss altitudes`() {
        assertEquals(2.0, AltitudeLogic.median(listOf(3.0, 1.0, 2.0))!!, 0.0)
        assertEquals(2.5, AltitudeLogic.median(listOf(10.0, 1.0, 3.0, 2.0))!!, 0.0)
        assertNull(AltitudeLogic.median(emptyList()))
    }

    @Test
    fun `recent history is fine grained and long history coarse`() {
        val h = TrendHistory()
        for (s in 0..60) h.add(s * 1_000_000_000L, 1013f)
        assertTrue(h.snapshot().size >= 60)
        for (s in 61..1_200) h.add(s * 1_000_000_000L, 1013f)
        assertTrue(h.snapshot().size in 110..130)
        assertTrue(h.snapshot().spanMillis > 1_100_000)
    }
}
