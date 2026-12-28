package dev.toolbox.feature.datasource

import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SpanHistory
import dev.toolbox.core.source.TestFrameClock
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HoldLastTest {

    private val ms = 1_000_000L
    private val s = 1_000_000_000L

    private fun reading(v: Float, t: Long) = SensorReading(floatArrayOf(v), t, SensorAccuracy.HIGH, 50f)

    private class Probe {
        val out = mutableListOf<HistorySnapshot>()
        lateinit var job: Job

        /** 等过几帧。 */
        var frames = 0

        /** 最后一份快照里的点：毫秒、数值。 */
        val points: List<Pair<Long, Float>>
            get() = out.last().let { h -> List(h.size) { h.timeAt(it) / 1_000_000 to h.valueAt(it, 0) } }
    }

    /** 虚拟时间里 25 ms 一帧（比 60 Hz 的上限慢，每帧都出）；读数的时钟、单调时钟也用虚拟时间。 */
    private fun TestScope.record(
        upstream: Flow<SensorReading>,
        history: SpanHistory = SpanHistory(1),
        span: Flow<HistorySpan> = flowOf(HistorySpan.TEN_SECONDS),
        now: () -> Long = { testScheduler.currentTime * ms },
    ): Probe {
        val probe = Probe()
        val clock = TestFrameClock(testScheduler, periodMillis = 25)
        probe.job = backgroundScope.launch {
            upstream.recordHeld(
                history = history,
                span = span,
                now = now,
                frames = FrameClock { clock.awaitFrame().also { probe.frames++ } },
                drawOn = EmptyCoroutineContext,
                nanoClock = { testScheduler.currentTime * ms },
            ).collect { probe.out += it }
        }
        runCurrent()
        return probe
    }

    @Test
    fun `an idle sensor keeps scrolling with its last value, one point per frame`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val probe = record(upstream)
        upstream.emit(reading(5f, 0))
        advanceTimeBy(350)
        runCurrent()
        // 100 ms 之前不补；之后每帧（25 ms）补一个，时间按实际过去的时长往后推
        assertEquals(listOf(0L) + (100L..350L step 25L), probe.points.map { it.first })
        assertTrue(probe.points.all { it.second == 5f })
        // 读数来了立刻出一份，之后一帧一份
        assertEquals(12, probe.out.size)
    }

    @Test
    fun `a continuous sensor gets no extra points`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val probe = record(upstream)
        repeat(7) {
            upstream.emit(reading(it.toFloat(), testScheduler.currentTime * ms))
            delay(30)
        }
        runCurrent()
        assertEquals(List(7) { it * 30L to it.toFloat() }, probe.points)
    }

    @Test
    fun `once the whole window is flat it rests until the value changes`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val probe = record(upstream)
        upstream.emit(reading(5f, 0))
        advanceTimeBy(11_000)
        // 最后一份快照里，线从左边缘一直到右边缘
        assertTrue(probe.points.last().first - probe.points.first().first >= 10_000)
        val frames = probe.frames
        val snapshots = probe.out.size
        val flat = probe.points
        advanceTimeBy(60_000)
        // 同一个数再来一遍也不用画
        upstream.emit(reading(5f, testScheduler.currentTime * ms))
        runCurrent()
        assertEquals(frames, probe.frames)
        assertEquals(snapshots, probe.out.size)

        // 变了：先把原来那幅画整个挪到现在，画过一帧（纵轴的时间也就跟上了）
        upstream.emit(reading(6f, testScheduler.currentTime * ms))
        runCurrent()
        assertEquals(snapshots + 1, probe.out.size)
        assertEquals(70_983L, probe.points.last().first)
        assertEquals(flat.map { it.second }, probe.points.map { it.second })
        val moved = probe.points.last().first - flat.last().first
        assertTrue(flat.zip(probe.points).all { (a, b) -> b.first - a.first in moved - 1..moved + 1 })
        // 再出变了的，歇着的那一段已经补齐，台阶是竖直的
        advanceTimeBy(50)
        runCurrent()
        assertEquals(snapshots + 2, probe.out.size)
        val points = probe.points
        assertEquals(71_000L to 6f, points.last())
        assertEquals(71_000L to 5f, points[points.size - 2])
        assertTrue(points.zipWithNext().all { (a, b) -> b.first - a.first <= 28 })
        assertTrue(points.last().first - points.first().first >= 10_000)

        // 变过以后还要等纵轴收到位，多滚 10 秒才歇
        advanceTimeBy(19_000)
        val moving = probe.frames
        advanceTimeBy(500)
        assertTrue(probe.frames > moving)
        advanceTimeBy(2_000)
        val rested = probe.frames
        advanceTimeBy(5_000)
        assertEquals(rested, probe.frames)
    }

    @Test
    fun `a longer span picked while resting is up to date and scrolls on until it is flat too`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val span = MutableStateFlow(HistorySpan.TEN_SECONDS)
        val probe = record(upstream, span = span)
        upstream.emit(reading(5f, 0))
        advanceTimeBy(40_000)
        runCurrent()
        span.value = HistorySpan.ONE_MINUTE
        runCurrent()
        assertEquals(HistorySpan.ONE_MINUTE.windowNanos, probe.out.last().windowNanos)
        assertEquals(0L, probe.points.first().first)
        assertEquals(40_000L, probe.points.last().first)
        advanceTimeBy(10_000)
        assertTrue(probe.points.last().first >= 49_900)
        advanceTimeBy(11_000)
        val rested = probe.frames
        advanceTimeBy(5_000)
        assertEquals(rested, probe.frames)
    }

    @Test
    fun `leaving while resting puts the break where the page was left`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>(replay = 1)
        val history = SpanHistory(1)
        val first = record(upstream, history)
        upstream.emit(reading(5f, 0))
        advanceTimeBy(30_000)
        first.job.cancel()
        advanceTimeBy(10_000)
        // 数据源重放的旧读数画在现在，离开到回来之间断开
        val points = record(upstream, history, flowOf(HistorySpan.ONE_MINUTE)).points
        assertEquals(40_000L to 5f, points.last())
        assertEquals(30_000L, points[points.size - 2].first)
        assertTrue(points[points.size - 2].second.isNaN())
        assertEquals(30_000L to 5f, points[points.size - 3])
    }

    @Test
    fun `a span that refreshes slowly still gets sixty points a second`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val history = SpanHistory(1)
        val probe = record(upstream, history, flowOf(HistorySpan.TEN_MINUTES))
        upstream.emit(reading(5f, 0))
        advanceTimeBy(5_000)
        assertTrue("${probe.out.size}", probe.out.size in 45..51)
        val dense = history.snapshot(HistorySpan.TEN_SECONDS)
        assertTrue((1 until dense.size - 1).all { dense.timeAt(it + 1) - dense.timeAt(it) <= 28 * ms })
    }

    @Test
    fun `timestamps never go backwards`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val probe = record(upstream)
        upstream.emit(reading(1f, 0))
        advanceTimeBy(250)
        runCurrent()
        // 真读数的事件时间早于已经补出去的点（传递有延迟）
        upstream.emit(reading(2f, 150 * ms))
        advanceTimeBy(25)
        runCurrent()
        assertEquals(250L to 2f, probe.points.last())
        assertTrue(probe.points.zipWithNext().all { (a, b) -> b.first >= a.first })
    }

    @Test
    fun `nothing happens before the first reading and the flow ends with its source`() = runTest {
        val probe = record(MutableSharedFlow())
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(probe.out.isEmpty())
        assertEquals(0, probe.frames)
        // 最后一条读数一定在最后一份快照里
        val all = flowOf(reading(1f, 0), reading(2f, 40 * ms)).recordHeld(
            history = SpanHistory(1),
            span = flowOf(HistorySpan.TEN_SECONDS),
            now = { 0L },
            frames = TestFrameClock(testScheduler),
            drawOn = EmptyCoroutineContext,
            nanoClock = { 0L },
        ).toList()
        assertEquals(2, all.last().size)
    }

    @Test
    fun `an old first reading is moved to now`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val probe = record(upstream, now = { 60 * s })
        // 「变化时才上报」的传感器一注册就补发一条很久以前的读数：画在现在，不在图外面
        upstream.emit(reading(5f, 1 * s))
        runCurrent()
        assertEquals(listOf(60_000L to 5f), probe.points)
        // 时间只往前走
        upstream.emit(reading(6f, 2 * s))
        advanceTimeBy(25)
        runCurrent()
        assertEquals(60_000L to 6f, probe.points.last())
    }

    @Test
    fun `only what the chart draws decides whether it is flat`() {
        var clock = 0L
        val line = HeldLine(SpanHistory(1), now = { clock }, nanoClock = { clock })
        val short = HistorySpan.TEN_SECONDS.windowNanos
        for (i in 0..110) {
            clock = i * 100 * ms
            // 第二个分量一直在变，图上不画它：只有第一条算变了
            assertEquals(i == 0, line.take(SensorReading(floatArrayOf(5f, i.toFloat()), clock, SensorAccuracy.HIGH, null)))
        }
        assertTrue(line.isFlat(short))
        assertEquals(HeldLine.FOREVER, line.untilHold(short))
        assertFalse(line.isFlat(HistorySpan.ONE_MINUTE.windowNanos))
        assertEquals(100 * ms, line.untilHold(HistorySpan.ONE_MINUTE.windowNanos))
        assertTrue(line.take(SensorReading(floatArrayOf(6f, 0f), clock, SensorAccuracy.HIGH, null)))
        assertFalse(line.isFlat(short))
    }

    @Test
    fun `a sensor that keeps reporting the same value rests too and wakes when it changes`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val history = SpanHistory(1)
        val probe = record(upstream, history)
        repeat(550) {
            upstream.emit(reading(5f, testScheduler.currentTime * ms))
            delay(20)
        }
        val frames = probe.frames
        val snapshots = probe.out.size
        // 照样一条条来：不等帧、不出快照，历史里照样记
        repeat(100) {
            upstream.emit(reading(5f, testScheduler.currentTime * ms))
            delay(20)
        }
        assertEquals(frames, probe.frames)
        assertEquals(snapshots, probe.out.size)
        assertEquals(12_980 * ms, history.latestNanos)
        upstream.emit(reading(6f, testScheduler.currentTime * ms))
        advanceTimeBy(50)
        runCurrent()
        assertEquals(snapshots + 2, probe.out.size)
        assertEquals(listOf(12_980L to 5f, 13_000L to 6f), probe.points.takeLast(2))
    }
}
