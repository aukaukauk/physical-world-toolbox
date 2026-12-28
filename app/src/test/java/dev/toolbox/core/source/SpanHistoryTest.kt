package dev.toolbox.core.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpanHistoryTest {

    private val s = 1_000_000_000L
    private fun reading(t: Long, v: Float) = SensorReading(floatArrayOf(v), t, SensorAccuracy.HIGH, null)

    @Test
    fun `each span keeps its own window`() {
        val h = SpanHistory(1)
        for (t in 0..700L) h.add(t * s, floatArrayOf(t.toFloat()))
        for (span in HistorySpan.entries) {
            val snap = h.snapshot(span)
            assertEquals(700 * s, snap.timeAt(snap.size - 1))
            assertEquals(700 * s - span.windowNanos, snap.timeAt(0))
        }
        assertEquals(700 * s, h.latestNanos)
    }

    @Test
    fun `peaks survive in the longest span`() {
        val h = SpanHistory(1)
        // 50 Hz 十分钟，中间只有一条是尖峰
        for (i in 0 until 30_000) h.add(i * 20_000_000L, floatArrayOf(if (i == 12_345) 9f else 0f))
        val snap = h.snapshot(HistorySpan.TEN_MINUTES)
        assertTrue(snap.size < 5_000)
        assertTrue((0 until snap.size).any { snap.valueAt(it, 0) == 9f })
    }

    @Test
    fun `a break leaves a gap in the line`() {
        val h = RollingHistory(1)
        h.breakLine()
        assertNull(h.latestNanos)
        h.add(0, floatArrayOf(1f))
        h.breakLine()
        h.breakLine()
        h.add(s, floatArrayOf(2f))
        val snap = h.snapshot()
        assertEquals(3, snap.size)
        assertTrue(snap.valueAt(1, 0).isNaN())
    }

    @Test
    fun `coming back keeps the old line, skips the replayed reading and breaks`() = runTest {
        val history = SpanHistory(1)
        val source = MutableSharedFlow<SensorReading>(replay = 1, extraBufferCapacity = 64)
        val span = MutableStateFlow(HistorySpan.TEN_SECONDS)
        val out = mutableListOf<HistorySnapshot>()
        fun start() = backgroundScope.launch {
            source.recordInto(history, span, clock = TestFrameClock(testScheduler, periodMillis = 16)).collect { out += it }
        }
        val first = start()
        source.emit(reading(1 * s, 1f))
        advanceTimeBy(50)
        runCurrent()
        assertEquals(1, out.last().size)
        first.cancel()
        runCurrent()
        start()
        advanceTimeBy(50)
        runCurrent()
        // 回来先看到旧的线；重放的那条不再记一遍
        assertEquals(1f, out.last().valueAt(0, 0))
        source.emit(reading(3 * s, 3f))
        advanceTimeBy(50)
        runCurrent()
        val snap = out.last()
        assertEquals(3, snap.size)
        assertTrue(snap.valueAt(1, 0).isNaN())
        assertEquals(3f, snap.valueAt(2, 0))
    }

    @Test
    fun `switching the span redraws without a new reading`() = runTest {
        val history = SpanHistory(1)
        val source = MutableSharedFlow<SensorReading>(replay = 1, extraBufferCapacity = 64)
        val span = MutableStateFlow(HistorySpan.TEN_SECONDS)
        val out = mutableListOf<HistorySnapshot>()
        backgroundScope.launch {
            source.recordInto(history, span, clock = TestFrameClock(testScheduler, periodMillis = 16)).collect { out += it }
        }
        runCurrent()
        for (t in 0..30L) source.emit(reading(t * s, t.toFloat()))
        advanceTimeBy(50)
        runCurrent()
        assertEquals(11, out.last().size)
        span.value = HistorySpan.ONE_MINUTE
        advanceTimeBy(50)
        runCurrent()
        assertEquals(31, out.last().size)
    }
}
