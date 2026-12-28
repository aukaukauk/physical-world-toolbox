package dev.toolbox.feature.datasource

import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.TestFrameClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HoldLastTest {

    private fun reading(v: Float, t: Long, rate: Float? = 50f) = SensorReading(floatArrayOf(v), t, SensorAccuracy.HIGH, rate)

    /** 虚拟时间里 25 ms 一帧（比 60 Hz 的上限慢，每帧都补）；单调时钟也用虚拟时间。 */
    private fun TestScope.startHolding(upstream: MutableSharedFlow<SensorReading>): MutableList<SensorReading> {
        val out = mutableListOf<SensorReading>()
        val clock = { testScheduler.currentTime * 1_000_000L }
        val frames = TestFrameClock(testScheduler, periodMillis = 25)
        backgroundScope.launch {
            upstream.holdLast(holdAfterMillis = 100, frames = frames, nanoClock = clock).collect { out += it }
        }
        runCurrent()
        return out
    }

    @Test
    fun `an idle sensor keeps scrolling with its last value, one point per frame`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val out = startHolding(upstream)
        upstream.emit(reading(5f, 1_000_000_000L))
        advanceTimeBy(350)
        runCurrent()
        // 100 ms 之前不补；之后每帧（25 ms）补一个，时间按实际过去的时长往后推
        val times = out.map { it.timestampNanos }
        assertEquals(1_000_000_000L, times.first())
        assertEquals(1_100_000_000L, times[1])
        assertEquals(1_350_000_000L, times.last())
        assertTrue(times.drop(1).zipWithNext().all { (a, b) -> b - a == 25_000_000L })
        assertTrue(out.all { it.values[0] == 5f })
        assertTrue(out.drop(1).all { it.sampleRateHz == null })
    }

    @Test
    fun `a continuous sensor passes through untouched`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val out = startHolding(upstream)
        val sent = (0 until 7).map { reading(it.toFloat(), it * 30_000_000L) }
        for (r in sent) {
            upstream.emit(r)
            delay(30)
        }
        runCurrent()
        assertEquals(sent, out)
    }

    @Test
    fun `a continuous sensor does not wake up every frame`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        var frames = 0
        val clock = TestFrameClock(testScheduler, periodMillis = 16)
        val counting = FrameClock { clock.awaitFrame().also { frames++ } }
        backgroundScope.launch {
            upstream.holdLast(holdAfterMillis = 100, frames = counting, nanoClock = { testScheduler.currentTime * 1_000_000L }).collect { }
        }
        runCurrent()
        repeat(200) {
            upstream.emit(reading(it.toFloat(), it * 20_000_000L))
            delay(20)
        }
        assertEquals(0, frames)
        // 停下来以后按帧补
        advanceTimeBy(1_000)
        assertTrue("$frames", frames in 50..62)
    }

    @Test
    fun `timestamps never go backwards`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val out = startHolding(upstream)
        upstream.emit(reading(1f, 1_000_000_000L))
        advanceTimeBy(250)
        runCurrent()
        // 真读数的事件时间早于已经补出去的点（传递有延迟）
        upstream.emit(reading(2f, 1_150_000_000L))
        runCurrent()
        val last = out.last()
        assertEquals(2f, last.values[0])
        assertEquals(1_250_000_000L, last.timestampNanos)
        assertTrue(out.zipWithNext().all { (a, b) -> b.timestampNanos >= a.timestampNanos })
    }

    @Test
    fun `nothing is invented before the first reading and the flow ends with its source`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val out = startHolding(upstream)
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(out.isEmpty())
        val frames = TestFrameClock(testScheduler, periodMillis = 25)
        assertEquals(1, flowOf(reading(1f, 0L)).holdLast(holdAfterMillis = 100, frames = frames) { 0L }.toList().size)
    }

    @Test
    fun `an old first reading is moved to now`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val out = mutableListOf<SensorReading>()
        backgroundScope.launch {
            upstream.holdLast(
                holdAfterMillis = 100,
                frames = TestFrameClock(testScheduler, periodMillis = 25),
                nanoClock = { testScheduler.currentTime * 1_000_000L },
                now = { 60_000_000_000L },
            ).collect { out += it }
        }
        runCurrent()
        // 「变化时才上报」的传感器一注册就补发一条很久以前的读数：画在现在，不在图外面
        upstream.emit(reading(5f, 1_000_000_000L))
        runCurrent()
        assertEquals(60_000_000_000L, out.single().timestampNanos)
        // 时间只往前走
        upstream.emit(reading(6f, 2_000_000_000L))
        runCurrent()
        assertEquals(60_000_000_000L, out.last().timestampNanos)
        assertEquals(6f, out.last().values[0])
    }
}
