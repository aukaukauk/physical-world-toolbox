package dev.toolbox.feature.gnsstime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToLong

class GnssTimeMathTest {

    private val ms = 1_000_000L
    private val s = 1_000_000_000L

    @Test
    fun `system offset folds the wall clock back to the epoch`() {
        val utc = 1_700_000_000_000L * ms
        // 历元在开机时钟 100 s；100.2505 s 时墙上时钟实际在「卫星 UTC + 253.5 ms」，截断读到 253 → 手机快 3 ms
        val offset = GnssTimeMath.systemOffsetNanos(utc, 100 * s, 1_700_000_000_253L, 100 * s + 250 * ms + 500_000L)
        assertEquals(3 * ms, offset)
        assertEquals(-7 * ms, GnssTimeMath.systemOffsetNanos(utc, 100 * s, 1_700_000_000_243L, 100 * s + 250 * ms + 500_000L))
    }

    @Test
    fun `truncated millisecond readings are not biased early`() {
        assertEquals(253 * ms + 500_000L, GnssTimeMath.truncatedMillisToNanos(253L))
        // 手机和卫星完全一致：墙上时钟在一毫秒里的各个位置读，截断后的平均偏差应为 0
        val utc = 1_700_000_000_000L * ms
        val offsets = (0 until 10).map { i ->
            val sampleErt = 100 * s + 250 * ms + i * 100_000L + 50_000L
            val trueWall = utc + (sampleErt - 100 * s)
            GnssTimeMath.systemOffsetNanos(utc, 100 * s, Math.floorDiv(trueWall, ms), sampleErt)
        }
        assertEquals(0L, offsets.sum())
        assertTrue(offsets.all { kotlin.math.abs(it) < 500_000L })
    }

    @Test
    fun `paired epoch must be between now and five seconds ago`() {
        val now = 10 * s
        assertEquals(now - 200 * ms, GnssTimeMath.pairedEpochNanos(now - 200 * ms, now))
        assertEquals(now, GnssTimeMath.pairedEpochNanos(now, now))
        assertEquals(now - 5 * s, GnssTimeMath.pairedEpochNanos(now - 5 * s, now))
        assertNull(GnssTimeMath.pairedEpochNanos(now + 100 * ms, now))
        assertNull(GnssTimeMath.pairedEpochNanos(now - 6 * s, now))
        assertNull(GnssTimeMath.pairedEpochNanos(null, now))
    }

    @Test
    fun `clock sample takes the midpoint and drops interrupted reads`() {
        val elapsed = ArrayDeque(listOf(100L, 300L))
        assertEquals(ClockSample(200L, 5L), GnssTimeMath.sampleClocks({ elapsed.removeFirst() }, { 5L }))
        val slow = ArrayDeque(listOf(0L, 2 * ms))
        assertNull(GnssTimeMath.sampleClocks({ slow.removeFirst() }, { 5L }))
    }

    @Test
    fun `elapsed minus nanoTime uses the tightest bracket`() {
        val nano = ArrayDeque(listOf(0L, 10L, 20L, 60L, 70L, 74L))
        val elapsed = ArrayDeque(listOf(1_000L, 1_025L, 1_076L))
        assertEquals(1_004L, GnssTimeMath.ertMinusNanoTime({ elapsed.removeFirst() }, { nano.removeFirst() }))
    }

    @Test
    fun `tracker shows the median and resets on a jump`() {
        val t = OffsetTracker()
        listOf(2, 3, 4, 3, 2, 4, 3, 3, 2, 4).forEachIndexed { i, v -> assertFalse(t.add(i * s, v * ms)) }
        assertEquals(3 * ms, t.medianNanos)
        assertEquals(1 * ms, t.jitterNanos)
        // 系统时钟被改了：窗口清空，从这一个重新开始
        assertTrue(t.add(10 * s, 500 * ms))
        assertEquals(500 * ms, t.medianNanos)
        assertNull(t.jitterNanos)
        assertEquals(listOf(OffsetPoint(10 * s, 500 * ms)), t.points)
    }

    @Test
    fun `a looser jump threshold keeps noisy samples in the window`() {
        val t = OffsetTracker()
        listOf(3, 83, 3, 83, 3).forEachIndexed { i, v -> assertFalse(t.add(i * s, v * ms, GnssTimeMath.LOOSE_JUMP_NANOS)) }
        assertEquals(5, t.points.size)
        assertEquals(3 * ms, t.medianNanos)
        // 同样的 80 ms 按配对样本的门槛就算跳变
        assertTrue(t.add(5 * s, 83 * ms))
        // 粗略门槛下真改了时钟（差 2 秒）仍然清空
        assertTrue(t.add(6 * s, 2_083 * ms, GnssTimeMath.LOOSE_JUMP_NANOS))
        assertEquals(listOf(OffsetPoint(6 * s, 2_083 * ms)), t.points)
    }

    @Test
    fun `jitter is half the ten to ninety percentile spread`() {
        val t = OffsetTracker()
        (0..10).forEach { t.add(it * s, it * ms) }
        assertEquals(4 * ms, t.jitterNanos)
        assertEquals(OffsetTracker().medianNanos, null)
    }

    @Test
    fun `median uses the last ten and the window keeps thirty`() {
        val t = OffsetTracker()
        repeat(25) { t.add(it * s, 3 * ms) }
        repeat(10) { t.add((25 + it) * s, 4 * ms) }
        assertEquals(4 * ms, t.medianNanos)
        // 窗口里是 20 个 3 ms 和 10 个 4 ms
        assertEquals(500_000L, t.jitterNanos)
        assertEquals(35, t.points.size)
    }

    @Test
    fun `history keeps ten minutes`() {
        val t = OffsetTracker()
        t.add(0L, 3 * ms)
        t.add(300 * s, 3 * ms)
        t.add(601 * s, 3 * ms)
        assertEquals(listOf(300 * s, 601 * s), t.points.map { it.ertNanos })
    }

    @Test
    fun `drift is the least squares slope in ms per hour`() {
        // 每秒一个点，斜率正好 +1 ms / 小时，再叠上 ±1 ms 的交替误差
        val points = List(600) { i ->
            val offsetMs = i / 3_600.0 + if (i % 2 == 0) 1.0 else -1.0
            OffsetPoint(i * s, (offsetMs * ms).roundToLong())
        }
        assertEquals(1.0, GnssTimeMath.driftMsPerHour(points)!!, 0.1)
        val tracker = OffsetTracker()
        points.forEach { tracker.add(it.ertNanos, it.offsetNanos) }
        assertEquals(1.0, tracker.driftMsPerHour()!!, 0.1)
    }

    @Test
    fun `drift needs enough points and span`() {
        val few = List(179) { OffsetPoint(it * s, it * ms) }
        assertNull(GnssTimeMath.driftMsPerHour(few))
        val short = List(200) { OffsetPoint(it * 500 * ms, it * ms) }
        assertNull(GnssTimeMath.driftMsPerHour(short))
        val enough = List(181) { OffsetPoint(it * s, 0L) }
        assertEquals(0.0, GnssTimeMath.driftMsPerHour(enough)!!, 1e-9)
    }

    @Test
    fun `tick frame and next second`() {
        assertEquals(24_000L, GnssTimeMath.tickFrame(1_500_000_000L, 1_000_000_000L, 48_000))
        assertEquals(400_000_000L, GnssTimeMath.nanosToNextSecond(1_699_999_999_600_000_000L))
        assertEquals(1_000_000_000L, GnssTimeMath.nanosToNextSecond(1_700_000_000_000_000_000L))
        assertEquals(1L, GnssTimeMath.nanosToNextSecond(-1L))
        assertEquals(20, GnssTimeMath.secondOfMinute(1_700_000_000L * s))
    }

    @Test
    fun `plan puts the next satellite second on the audio stream`() {
        // 下一个整秒在开机时钟 100.4 s；开机时钟比 nanoTime 大 30 s；第 0 帧在 nanoTime 69 s 放出来
        val plan = GnssTimeMath.planTick(1_699_999_999_600_000_000L, 100 * s, 30 * s, 69 * s, 48_000)
        assertEquals(TickPlan(67_200L, 20), plan)
    }

    @Test
    fun `anchor is kept when it moves less than half a millisecond modulo a second`() {
        assertTrue(GnssTimeMath.keepAnchor(1_000L, 1_010L, 48_000))
        assertTrue(GnssTimeMath.keepAnchor(1_000L, 49_010L, 48_000))
        assertTrue(GnssTimeMath.keepAnchor(1_000L, 990L, 48_000))
        assertFalse(GnssTimeMath.keepAnchor(1_000L, 1_100L, 48_000))
        assertFalse(GnssTimeMath.keepAnchor(1_000L, 1_024L, 48_000))
        val current = TickPlan(1_000L, 5)
        assertSame(current, GnssTimeMath.nextPlan(current, TickPlan(49_010L, 6), 48_000))
        assertEquals(TickPlan(1_100L, 5), GnssTimeMath.nextPlan(current, TickPlan(1_100L, 5), 48_000))
        assertEquals(TickPlan(7L, 1), GnssTimeMath.nextPlan(null, TickPlan(7L, 1), 48_000))
    }

    @Test
    fun `ticks expire after a minute without a locked epoch`() {
        assertTrue(GnssTimeMath.tickExpired(null, 0L))
        assertFalse(GnssTimeMath.tickExpired(0L, 60 * s))
        assertTrue(GnssTimeMath.tickExpired(0L, 60 * s + 1))
    }

    @Test
    fun `leap mismatch is an offset of about one second`() {
        assertTrue(GnssTimeMath.suspectLeapMismatch(1_020 * ms))
        assertTrue(GnssTimeMath.suspectLeapMismatch(-1_020 * ms))
        assertFalse(GnssTimeMath.suspectLeapMismatch(300 * ms))
        assertFalse(GnssTimeMath.suspectLeapMismatch(1_060 * ms))
    }

    @Test
    fun `verdict does not claim fast or slow inside resolution or jitter`() {
        assertEquals(OffsetVerdict.FAST, GnssTimeMath.verdict(3 * ms, 1_200_000L, coarse = false))
        assertEquals(OffsetVerdict.SLOW, GnssTimeMath.verdict(-3 * ms, null, coarse = false))
        assertEquals(OffsetVerdict.SAME, GnssTimeMath.verdict(400_000L, null, coarse = false))
        assertEquals(OffsetVerdict.SAME, GnssTimeMath.verdict(400_000L, 800_000L, coarse = false))
        assertEquals(OffsetVerdict.WITHIN_JITTER, GnssTimeMath.verdict(400_000L, 2 * ms, coarse = false))
        assertEquals(OffsetVerdict.WITHIN_JITTER, GnssTimeMath.verdict(2 * ms, 3 * ms, coarse = false))
        // 粗略模式 50 ms 显示成「+0.1 s」，结论跟着说快
        assertEquals(OffsetVerdict.FAST, GnssTimeMath.verdict(50 * ms, null, coarse = true))
        assertEquals(OffsetVerdict.SAME, GnssTimeMath.verdict(40 * ms, null, coarse = true))
        assertEquals(OffsetVerdict.FAST, GnssTimeMath.verdict(300 * ms, null, coarse = true))
    }

    @Test
    fun `verdict agrees with the rounded reading`() {
        // 0.7 ms 显示成「+1」，不能配「差不到 1 毫秒」
        assertEquals(OffsetText("+1", false), GnssTimeFormat.offset(700_000L, coarse = false))
        assertEquals(OffsetVerdict.FAST, GnssTimeMath.verdict(700_000L, 300_000L, coarse = false))
        // −0.5 ms 显示成「0」：不说慢
        assertEquals(OffsetText("0", false), GnssTimeFormat.offset(-500_000L, coarse = false))
        assertEquals(OffsetVerdict.SAME, GnssTimeMath.verdict(-500_000L, null, coarse = false))
        assertEquals(OffsetVerdict.SLOW, GnssTimeMath.verdict(-600_000L, null, coarse = false))
        // 显示不是 0 但没超出抖动
        assertEquals(OffsetVerdict.WITHIN_JITTER, GnssTimeMath.verdict(700_000L, 900_000L, coarse = false))
        // 粗略模式 60 ms 显示成「+0.1」
        assertEquals(OffsetText("+0.1", true), GnssTimeFormat.offset(60 * ms, coarse = true))
        assertEquals(OffsetVerdict.FAST, GnssTimeMath.verdict(60 * ms, null, coarse = true))
    }

    @Test
    fun `unpaired readings do not claim fast or slow within the callback delay`() {
        assertEquals(OffsetVerdict.UNPAIRED, GnssTimeMath.verdict(203 * ms, 16 * ms, coarse = false, unpaired = true))
        assertEquals(OffsetVerdict.UNPAIRED, GnssTimeMath.verdict(20 * ms, null, coarse = false, unpaired = true))
        assertEquals(OffsetVerdict.UNPAIRED, GnssTimeMath.verdict(-300 * ms, null, coarse = false, unpaired = true))
        // 差到秒级，回调延迟改变不了结论
        assertEquals(OffsetVerdict.FAST, GnssTimeMath.verdict(3_200 * ms, 20 * ms, coarse = false, unpaired = true))
        assertEquals(OffsetVerdict.SLOW, GnssTimeMath.verdict(-900 * ms, 20 * ms, coarse = false, unpaired = true))
    }

    @Test
    fun `offset format`() {
        assertEquals(OffsetText("+3", false), GnssTimeFormat.offset(3 * ms, coarse = false))
        assertEquals(OffsetText("−12", false), GnssTimeFormat.offset(-12 * ms, coarse = false))
        assertEquals(OffsetText("0", false), GnssTimeFormat.offset(0L, coarse = false))
        assertEquals(OffsetText("0", false), GnssTimeFormat.offset(-400_000L, coarse = false))
        assertEquals(OffsetText("+1.24", true), GnssTimeFormat.offset(1_240 * ms, coarse = false))
        assertEquals(OffsetText("+1.00", true), GnssTimeFormat.offset(999_600_000L, coarse = false))
        assertEquals(OffsetText("12", false), GnssTimeFormat.offset(-12 * ms, coarse = false, signed = false))
        assertEquals(OffsetText("+0.3", true), GnssTimeFormat.offset(320 * ms, coarse = true))
        assertEquals(OffsetText("−1.3", true), GnssTimeFormat.offset(-1_260 * ms, coarse = true))
        assertEquals(OffsetText("0.0", true), GnssTimeFormat.offset(20 * ms, coarse = true))
    }

    @Test
    fun `number formats`() {
        assertEquals("+2.4", GnssTimeFormat.signedTenths(2.44))
        assertEquals("−41.3", GnssTimeFormat.signedTenths(-41.26))
        assertEquals("0.0", GnssTimeFormat.signedTenths(-0.04))
        assertEquals("2.5", GnssTimeFormat.magnitude(2.5))
        assertEquals("19", GnssTimeFormat.magnitude(18.5))
        assertEquals("2.5", GnssTimeFormat.millis(2_500_000.0))
        assertEquals("252818", GnssTimeFormat.tow(252_818.7))
    }

    @Test
    fun `clock and zone formats`() {
        assertEquals("13:54:00", GnssTimeFormat.clock(1_764_770_040_000L))
        assertEquals("21:54:00", GnssTimeFormat.clock(1_764_770_040_999L, 8 * 3_600))
        assertEquals("23:59:59", GnssTimeFormat.clock(-1_000L))
        assertEquals("UTC", GnssTimeFormat.utcOffset(0))
        assertEquals("UTC+8", GnssTimeFormat.utcOffset(8 * 3_600))
        assertEquals("UTC−3:30", GnssTimeFormat.utcOffset(-12_600))
        assertEquals("UTC+5:30", GnssTimeFormat.utcOffset(19_800))
        assertEquals("UTC−3", GnssTimeFormat.utcOffset(-3 * 3_600))
        assertEquals("UTC+13:45", GnssTimeFormat.utcOffset(13 * 3_600 + 45 * 60))
    }

    @Test
    fun `the trend keeps one median per bucket`() {
        fun at(second: Int, millis: Long) = OffsetPoint(second * 1_000_000_000L, millis * 1_000_000L)
        val trend = offsetTrend(listOf(at(0, 1), at(1, 9), at(2, 3), at(5, 4), at(6, 6)))
        assertEquals(listOf(at(2, 3), at(6, 5)), trend)
        assertEquals(emptyList<OffsetPoint>(), offsetTrend(emptyList()))
    }

    @Test
    fun `the dial stops on the second of the clock`() {
        assertEquals(0, GnssTimeFormat.secondOfMinute(1_764_770_040_000L))
        assertEquals(59, GnssTimeFormat.secondOfMinute(1_764_770_039_999L))
    }
}
