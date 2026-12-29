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
    fun `readings are averaged into buckets`() {
        val trend = PressureTrend(firstBucketNanos = 10 * second)
        for (s in 0 until 25) trend.add(s * second, if (s % 2 == 0) 1000f else 1002f)
        val snap = trend.snapshot()
        // 两段已经结束（各放在段里读数的中间），加上正在累积的一段（放在最新读数的时间）
        assertArrayEquals(longArrayOf(4_500, 14_500, 24_000), snap.times)
        assertEquals(1001f, snap.values[0], 1e-4f)
        assertEquals(1001f, snap.values[1], 1e-4f)
        // 20–24 s：1000、1002、1000、1002、1000
        assertEquals(1000.8f, snap.values[2], 1e-4f)
        assertEquals(19_500L, snap.spanMillis)
    }

    @Test
    fun `a gap breaks the curve with a NaN point`() {
        val trend = PressureTrend(firstBucketNanos = 10 * second)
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
    fun `old points are dropped`() {
        val trend = PressureTrend(firstBucketNanos = second, keepNanos = 5 * second)
        for (s in 0 until 20) trend.add(s * second, 1000f + s)
        val snap = trend.snapshot()
        assertEquals(1019f, snap.values.last(), 0f)
        assertEquals(1014f, snap.values.first(), 0f)
    }

    @Test
    fun `merging keeps the span and the shape`() {
        val trend = PressureTrend(firstBucketNanos = second, maxPoints = 100)
        // 一条斜线：怎么合并都还在这条线上
        for (s in 0 until 1_000) {
            trend.add(s * second, 1000f + s * 0.01f)
            assertTrue(trend.snapshot().size <= 101)
        }
        val snap = trend.snapshot()
        assertTrue(snap.size >= 50)
        assertTrue(snap.spanMillis > 980_000)
        // 最后一点是还没满的一段：值是这一段的平均，时间是最新读数的时间，不在线上
        for (i in 0 until snap.size - 1) assertEquals(1000f + snap.times[i] / 1000f * 0.01f, snap.values[i], 0.01f)
    }

    @Test
    fun `merging does not bridge a gap`() {
        val trend = PressureTrend(firstBucketNanos = second, maxPoints = 40)
        for (s in 0 until 15) trend.add(s * second, 1000f)
        for (s in 100 until 180) trend.add(s * second, 990f)
        val snap = trend.snapshot()
        assertEquals(1, snap.values.count { it.isNaN() })
        assertTrue(snap.values.filter { it.isFinite() }.all { it == 1000f || it == 990f })
    }

    @Test
    fun `many gaps never overflow`() {
        val trend = PressureTrend(firstBucketNanos = second, maxPoints = 10)
        for (i in 0 until 200) trend.add(i * 30 * second, 1000f)
        assertTrue(trend.snapshot().size <= 11)
    }

    @Test
    fun `six hours stay within the point limit`() {
        val trend = PressureTrend()
        for (i in 0 until 8 * 36_000) trend.add(i * second / 10, 1013f)
        val snap = trend.snapshot()
        assertTrue(snap.size in 500..PressureTrend.DEFAULT_MAX_POINTS + 1)
        assertEquals(6 * 3_600_000.0, snap.spanMillis.toDouble(), 60_000.0)
    }

    @Test
    fun `the chart window grows without steps`() {
        assertEquals(TrendSnapshot.MIN_WINDOW_MILLIS, TrendSnapshot.EMPTY.windowMillis)
        val trend = PressureTrend()
        var last = 0L
        // 每 40 毫秒一条，10 分钟：横轴每次只长一点点，从不跳档
        for (i in 0 until 15_000) {
            trend.add(i * 40_000_000L, 1013f)
            val window = trend.snapshot().windowMillis
            if (i > 0) assertTrue("$last -> $window", window - last in -400..400)
            last = window
        }
        assertTrue(last > 590_000)
    }

    @Test
    fun `the chart refreshes fast at first and slower later`() {
        assertTrue(PressureTrend.refreshNanos(0) <= 40_000_000L)
        assertEquals(100_000_000L, PressureTrend.refreshNanos(60_000))
        assertEquals(1_000_000_000L, PressureTrend.refreshNanos(3_600_000))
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
    fun `the summary keeps what the screen reader says`() {
        val times = longArrayOf(0L, 10_000L, 20_000L)
        for (k in -150..150) {
            val trend = TrendSnapshot(times, floatArrayOf(1000f, 1003f, 1000f + k * 0.013f))
            val note = TrendNote.of(trend)
            assertEquals(TrendWindow.MIN_1, note.window)
            val change = PressureTrend.change(trend, note.window.millis)!!.first.toDouble()
            assertEquals(BaroMath.formatSigned(change), BaroMath.formatSigned(note.changeHpa!!))
        }
    }

    @Test
    fun `the summary does not change with every snapshot`() {
        val times = longArrayOf(0L, 10_000L, 20_000L)
        fun noteAt(last: Float) = TrendNote.of(TrendSnapshot(times, floatArrayOf(1000f, 1003f, last)))
        assertEquals(noteAt(1000.08f), noteAt(1000.12f))
        // 降了一点点和升了一点点都念「0.0」
        assertEquals(noteAt(999.97f), noteAt(1000.03f))
        assertNull(TrendNote.of(TrendSnapshot(longArrayOf(0L), floatArrayOf(1000f))).changeHpa)
        assertEquals(TrendNote(TrendWindow.MIN_1, null), TrendNote.of(TrendSnapshot.EMPTY))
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
}
