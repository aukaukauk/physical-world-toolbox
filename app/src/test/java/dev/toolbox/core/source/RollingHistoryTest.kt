package dev.toolbox.core.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RollingHistoryTest {

    private val ms = 1_000_000L
    private val s = 1_000_000_000L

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
        val h = RollingHistory(axes = 2, windowNanos = 100 * s, capacity = 4)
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
    fun `snapshot flow throttles but never loses the last reading`() = runTest {
        val readings = MutableSharedFlow<SensorReading>()
        val out = mutableListOf<HistorySnapshot>()
        val job = launch {
            readings.historySnapshots(axes = 1, minIntervalNanos = 33 * ms).toList(out)
        }
        runCurrent()
        assertEquals(1, out.size) // 先发一个空快照
        assertTrue(out[0].isEmpty())

        fun reading(tMs: Long, v: Float) = SensorReading(floatArrayOf(v), tMs * ms, SensorAccuracy.HIGH, null)

        // 1 ms 一条，连发 10 条：第一条立即发，其余合并
        for (i in 0 until 10) {
            readings.emit(reading(i.toLong(), i.toFloat()))
            runCurrent()
        }
        assertEquals(2, out.size)
        assertEquals(1, out[1].size)
        // 间隔到了以后补发最后一条，缓冲里一条都没丢
        advanceTimeBy(40)
        runCurrent()
        assertEquals(3, out.size)
        assertEquals(10, out[2].size)
        assertEquals(9f, out[2].valueAt(9, 0))
        job.cancel()
    }
}
