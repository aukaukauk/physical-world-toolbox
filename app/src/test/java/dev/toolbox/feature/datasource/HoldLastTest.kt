package dev.toolbox.feature.datasource

import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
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

    private fun TestScope.startHolding(upstream: MutableSharedFlow<SensorReading>): MutableList<SensorReading> {
        val out = mutableListOf<SensorReading>()
        val clock = { testScheduler.currentTime * 1_000_000L }
        backgroundScope.launch { upstream.holdLast(periodMillis = 100, nanoClock = clock).collect { out += it } }
        runCurrent()
        return out
    }

    @Test
    fun `an idle sensor keeps scrolling with its last value`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val out = startHolding(upstream)
        upstream.emit(reading(5f, 1_000_000_000L))
        advanceTimeBy(350)
        runCurrent()
        assertEquals(
            listOf(1_000_000_000L, 1_100_000_000L, 1_200_000_000L, 1_300_000_000L),
            out.map { it.timestampNanos },
        )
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
        assertEquals(1_200_000_000L, last.timestampNanos)
        assertTrue(out.zipWithNext().all { (a, b) -> b.timestampNanos >= a.timestampNanos })
    }

    @Test
    fun `nothing is invented before the first reading and the flow ends with its source`() = runTest {
        val upstream = MutableSharedFlow<SensorReading>()
        val out = startHolding(upstream)
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(out.isEmpty())
        assertEquals(1, flowOf(reading(1f, 0L)).holdLast(periodMillis = 100) { 0L }.toList().size)
    }
}
