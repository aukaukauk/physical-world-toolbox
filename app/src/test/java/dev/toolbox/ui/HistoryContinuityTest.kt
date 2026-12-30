package dev.toolbox.ui

import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.SpanHistory
import dev.toolbox.ui.components.AxisState
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.TimeSeriesBuffer
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** 用另一份按原顺序逐列取出的快照当参照，不共享分段缓存。 */
class HistoryContinuityTest {
    private fun compare(expected: HistorySnapshot, actual: HistorySnapshot) {
        assertEquals(expected.axes, actual.axes)
        assertEquals(expected.endNanos, actual.endNanos)
        assertEquals(expected.size, actual.size)
        for (i in 0 until expected.size) {
            assertEquals(expected.timeAt(i), actual.timeAt(i))
            for (a in 0 until expected.axes) {
                assertEquals(expected.valueAt(i, a).toRawBits(), actual.valueAt(i, a).toRawBits())
            }
            assertEquals(expected.magnitudeAt(i).toRawBits(), actual.magnitudeAt(i).toRawBits())
        }
    }

    @Test fun `snapshot and chart match a fresh copy across skips rewrites gaps and reordering`() {
        val random = Random(12851)
        val axes = 5
        val h = RollingHistory(axes, windowNanos = 125_000_000, capacity = 83)
        val oracle = RollingHistory(axes, windowNanos = 125_000_000, capacity = 83)
        val identity = IntArray(axes) { it }
        val past = ArrayDeque<Pair<HistorySnapshot, HistorySnapshot>>()
        val chart = TimeSeriesBuffer(62, 4)
        val axis = AxisState()
        // 参照一侧每次换全新的缓冲（一定会重扫），但纵轴仍需记住之前的防抖和收缩状态。
        val fresh = AxisState()
        var nanos = -13_000_000L
        repeat(2500) { tick ->
            repeat(random.nextInt(1, 8)) {
                nanos += when {
                    tick % 176 == 0 -> -150_000L
                    tick % 503 == 0 -> 200_000_000L
                    tick % 17 == 0 -> 0L
                    else -> random.nextLong(1, 1_200_000L)
                }
                val v = FloatArray(random.nextInt(1, 7)) {
                    when (random.nextInt(10)) {
                        0 -> Float.NaN
                        1 -> -0f
                        2 -> 0f
                        else -> random.nextInt(-12, 13).toFloat()
                    }
                }
                h.add(nanos, v)
                oracle.add(nanos, v)
            }
            if (tick % 67 == 0) {
                h.breakLine()
                oracle.breakLine()
            }
            if (tick % 503 == 19) {
                h.clear()
                oracle.clear()
            }
            if (tick % 9 == 1) return@repeat
            val pair = oracle.snapshot(select = identity) to h.snapshot()
            if (tick % 13 == 0) past.addLast(pair)
            val (copy, snap) = if (past.size > 7 && tick % 7 == 0) past.removeFirst() else pair
            compare(copy, snap)
            val lines = if (tick % 83 < 60) listOf(0, 1, 2) else listOf(4, 3, 3, -1)
            if (tick % 107 == 0) chart.add(nanos, -1f)
            if (tick % 223 == 0) chart.clear()
            chart.setFrom(snap, lines, withMagnitude = true)
            val rebuilt = TimeSeriesBuffer(62, 4)
            rebuilt.setFrom(copy, lines, withMagnitude = true)
            assertEquals(rebuilt.size, chart.size)
            for (i in 0 until chart.size) {
                assertEquals(rebuilt.timeAt(i), chart.timeAt(i))
                repeat(4) { l -> assertEquals(rebuilt.valueAt(l, i).toRawBits(), chart.valueAt(l, i).toRawBits()) }
            }
            if (chart.isEmpty || tick % 7 == 0) return@repeat
            val first = if (tick % 19 == 0) random.nextInt(chart.size) else 0
            val shown = if (tick % 23 == 0) 2 else 4
            fun update(a: AxisState, b: TimeSeriesBuffer) =
                a.update(b, first, shown, ChartRange.Auto(), emptyList(), b.latestTime!!, smooth = tick % 10 != 0)
            val ok = update(fresh, rebuilt)
            assertEquals(ok, update(axis, chart))
            if (ok) {
                assertEquals(fresh.lo.toRawBits(), axis.lo.toRawBits())
                assertEquals(fresh.hi.toRawBits(), axis.hi.toRawBits())
            }
        }
        past.forEach { compare(it.first, it.second) }
    }

    @Test fun `fixed ten second rows always match the short window including after span changes`() {
        val full = SpanHistory(16)
        val lanes = SpanHistory.tenSeconds(16)
        val v = FloatArray(16)
        repeat(9_000) { i ->
            v[i % 16] = i.toFloat()
            full.add(i * 2_000_000L, v)
            lanes.add(i * 2_000_000L, v)
            if (i % 547 == 0) {
                full.breakLine()
                lanes.breakLine()
            }
            if (i % 809 == 0) full.snapshot(HistorySpan.TEN_MINUTES)
            if (i % 79 == 0) compare(full.snapshot(HistorySpan.TEN_SECONDS), lanes.snapshot(HistorySpan.TEN_SECONDS))
        }
    }
}
