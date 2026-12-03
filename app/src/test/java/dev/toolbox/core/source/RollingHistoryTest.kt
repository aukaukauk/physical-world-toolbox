package dev.toolbox.core.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.math.sqrt

@OptIn(ExperimentalCoroutinesApi::class)
class RollingHistoryTest {

    private val ms = 1_000_000L
    private val s = 1_000_000_000L

    private fun reading(tNanos: Long, vararg v: Float) = SensorReading(v, tNanos, SensorAccuracy.HIGH, null)

    @Test
    fun `keeps the window plus one point before it`() {
        val h = RollingHistory(axes = 1, windowNanos = 10 * s)
        for (t in 0..20) h.add(t * s, floatArrayOf(t.toFloat()))
        // 窗口是 [10 s, 20 s]；10 s 正好落在左边缘上，它就是「左边缘之前的最后一个点」，9 s 不再需要
        val snap = h.snapshot()
        assertEquals(10 * s, snap.timeAt(0))
        assertEquals(20 * s, snap.timeAt(snap.size - 1))
        assertEquals(11, snap.size)
        assertEquals(0f, snap.xFraction(0), 1e-6f)
        assertEquals(1f, snap.xFraction(snap.size - 1), 1e-6f)
    }

    @Test
    fun `on-change sensors keep the last value from before the window`() {
        val h = RollingHistory(axes = 1, windowNanos = 10 * s)
        h.add(0, floatArrayOf(5f))
        h.add(30 * s, floatArrayOf(7f))
        val snap = h.snapshot()
        // 0 s 那条在窗口外很远，但它是左边缘之前的最后一个值，要留着才能从左边画起
        assertEquals(2, snap.size)
        assertEquals(5f, snap.valueAt(0, 0))
        assertTrue(snap.xFraction(0) < 0f)
        // 右边缘用当前时间：曲线往左滚
        assertEquals(0.5f, snap.xFraction(1, endNanos = 35 * s), 1e-6f)
    }

    @Test
    fun `capacity drops the oldest`() {
        // 不分格：每条都存，满了丢最旧的
        val h = RollingHistory(axes = 2, windowNanos = 100 * s, capacity = 4, bucketNanos = 0)
        for (t in 0 until 10) h.add(t * ms, floatArrayOf(t.toFloat(), -t.toFloat()))
        val snap = h.snapshot()
        assertEquals(4, snap.size)
        assertEquals(6f, snap.valueAt(0, 0))
        assertEquals(-9f, snap.valueAt(3, 1))
    }

    @Test
    fun `missing axes are NaN and ranges ignore them`() {
        val h = RollingHistory(axes = 3)
        h.add(1, floatArrayOf(3f, 4f, 12f))
        h.add(2, floatArrayOf(1f))
        val snap = h.snapshot()
        assertTrue(snap.valueAt(1, 2).isNaN())
        assertEquals(13f, snap.magnitudeAt(0), 1e-5f)
        assertTrue(snap.magnitudeAt(1).isNaN())
        assertEquals(1f..12f, snap.range())
        assertEquals(4f..4f, snap.range(1))
        assertNull(HistorySnapshot.empty(3).range())
    }

    @Test
    fun `time going backwards starts over`() {
        val h = RollingHistory(axes = 1)
        h.add(5 * s, floatArrayOf(1f))
        h.add(6 * s, floatArrayOf(2f))
        h.add(1 * s, floatArrayOf(3f))
        assertEquals(1, h.size)
        assertEquals(1 * s, h.latestNanos)
    }

    @Test
    fun `snapshots are copies`() {
        val h = RollingHistory(axes = 1)
        h.add(1, floatArrayOf(1f))
        val snap = h.snapshot()
        h.add(2, floatArrayOf(2f))
        assertEquals(1, snap.size)
        assertEquals(2, h.snapshot().size)
    }

    @Test
    fun `a 120 Hz sensor keeps every reading for the whole ten seconds`() {
        val h = RollingHistory(axes = 1)
        val period = 1_000_000_000L / 120
        val n = 12 * 120
        for (i in 0 until n) h.add(i * period, floatArrayOf(i.toFloat()))
        val snap = h.snapshot()
        val last = (n - 1) * period
        assertEquals(last, snap.timeAt(snap.size - 1))
        assertTrue(snap.timeAt(0) <= last - HISTORY_WINDOW_NANOS)
        // 一格 10 ms 最多一两条，一条都没合并：窗口里的 1200 多条全在，加左边那一条
        val inside = (0 until n).count { it * period > last - HISTORY_WINDOW_NANOS }
        assertTrue(inside >= 1200)
        assertEquals(inside + 1, snap.size)
        assertTrue((1 until snap.size).all { snap.valueAt(it, 0) == snap.valueAt(it - 1, 0) + 1f })
    }

    @Test
    fun `a sensor much faster than requested still fills exactly ten seconds, as a min-max envelope`() {
        val h = RollingHistory(axes = 3)
        // 500 Hz、12 秒：z 在 -1 和 1 之间来回跳，x 是正弦
        val period = 2 * ms
        val n = 12 * 500
        for (i in 0 until n) h.add(i * period, floatArrayOf(sin(i * 0.3f), 1f, if (i % 2 == 0) -1f else 1f))
        val snap = h.snapshot()
        assertTrue("size ${snap.size}", snap.size <= HISTORY_CAPACITY)
        assertTrue("size ${snap.size}", snap.size >= 2 * HISTORY_BUCKETS - 2)
        val last = (n - 1) * period
        assertEquals(last, snap.timeAt(snap.size - 1))
        // 窗口不会因为点多而变短
        assertTrue(snap.timeAt(0) <= last - HISTORY_WINDOW_NANOS)
        // 包络没丢：每一格都同时有 -1 和 1
        assertEquals(-1f..1f, snap.range(2))
        for (i in 1 until snap.size - 1 step 2) {
            assertEquals(-1f, minOf(snap.valueAt(i, 2), snap.valueAt(i + 1, 2)))
            assertEquals(1f, maxOf(snap.valueAt(i, 2), snap.valueAt(i + 1, 2)))
        }
    }

    @Test
    fun `merged points keep the magnitude of the raw readings`() {
        val h = RollingHistory(axes = 3, windowNanos = 10 * s, bucketNanos = 10 * ms)
        h.add(0, floatArrayOf(3f, 0f, 0f))
        h.add(1 * ms, floatArrayOf(0f, 4f, 0f))
        h.add(2 * ms, floatArrayOf(0f, 0f, 12f))
        val snap = h.snapshot()
        assertEquals(2, snap.size)
        // 第一个点的时间是这一格的开始，第二个点跟到最新一条
        assertEquals(0L, snap.timeAt(0))
        assertEquals(2 * ms, snap.timeAt(1))
        // 各分量的最低、最高
        assertEquals(0f, snap.valueAt(0, 0))
        assertEquals(3f, snap.valueAt(1, 0))
        assertEquals(12f, snap.valueAt(1, 2))
        // 合成值是原始读数的 3 到 12，不是拿分量的最低、最高现算的 0 和 13
        assertEquals(3f, snap.magnitudeAt(0), 1e-5f)
        assertEquals(12f, snap.magnitudeAt(1), 1e-5f)
    }

    @Test
    fun `snapshots can carry only the picked axes`() {
        val h = RollingHistory(axes = 5)
        h.add(0, floatArrayOf(1f, 2f, 3f, 4f, 5f))
        val snap = h.snapshot(select = intArrayOf(4, 9))
        assertEquals(2, snap.axes)
        assertEquals(5f, snap.valueAt(0, 0))
        assertTrue(snap.valueAt(0, 1).isNaN())
        // 合成值照旧是原始前三个分量的
        assertEquals(sqrt(14f), snap.magnitudeAt(0), 1e-5f)
    }

    private fun TestScope.collectInto(flow: Flow<HistorySnapshot>): MutableList<HistorySnapshot> {
        val out = mutableListOf<HistorySnapshot>()
        backgroundScope.launch { flow.toList(out) }
        runCurrent()
        return out
    }

    @Test
    fun `snapshot flow copies at most once per frame and never loses the last reading`() = runTest {
        val readings = MutableSharedFlow<SensorReading>(extraBufferCapacity = 64)
        val out = collectInto(readings.historySnapshots(axes = 1, clock = TestFrameClock(testScheduler, periodMillis = 16)))
        assertEquals(1, out.size) // 先发一个空快照
        assertTrue(out[0].isEmpty())

        // 连发 10 条（事件时间各隔 10 ms，一格一条，不会被抽稀；都在同一帧里到达）：
        // 第一条立即出快照，其余合并到下一帧
        for (i in 0 until 10) readings.tryEmit(reading(i * 10 * ms, i.toFloat()))
        runCurrent()
        assertTrue(out.size in 2..3)
        advanceTimeBy(20)
        runCurrent()
        val last = out.last()
        assertEquals(10, last.size)
        assertEquals(9f, last.valueAt(9, 0))
        // 没有新读数就不再复制
        val count = out.size
        advanceTimeBy(200)
        runCurrent()
        assertEquals(count, out.size)
    }

    @Test
    fun `a new selection gets its own snapshot right away`() = runTest {
        val readings = MutableSharedFlow<SensorReading>(extraBufferCapacity = 64)
        val select = MutableStateFlow<IntArray?>(intArrayOf(1))
        val out = collectInto(
            readings.historySnapshots(axes = 3, select = select, clock = TestFrameClock(testScheduler, periodMillis = 16)),
        )
        readings.tryEmit(reading(0, 1f, 2f, 3f))
        advanceTimeBy(20)
        runCurrent()
        assertEquals(1, out.last().axes)
        assertEquals(2f, out.last().valueAt(0, 0))
        // 换通道：不等新读数
        select.value = intArrayOf(2)
        runCurrent()
        assertEquals(3f, out.last().valueAt(0, 0))
    }

    @Test
    fun `when the readings end the last ones still get a snapshot`() = runTest {
        val frames = TestFrameClock(testScheduler, periodMillis = 16)
        val out = flowOf(reading(0, 1f), reading(10 * ms, 2f), reading(20 * ms, 3f))
            .historySnapshots(axes = 1, clock = frames)
            .toList()
        assertTrue(out.first().isEmpty())
        assertEquals(3, out.last().size)
        assertEquals(3f, out.last().valueAt(2, 0))
    }
}
