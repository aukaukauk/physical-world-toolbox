package dev.toolbox.feature.noiserng

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 读数攒成一批一批交给引擎：只订阅还要的源，先后和到达时刻不变，采集时按时送 Tick。时间是虚拟的。 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoiseIntakeTest {
    private val accelerometer = NoiseSource.ACCELEROMETER
    private val light = NoiseSource.LIGHT

    /** 两路假传感器和收到的批次。 */
    private class Rig(scope: TestScope, wanted: Set<NoiseSource>) {
        private val scheduler = scope.testScheduler
        val demand = MutableStateFlow(NoiseDemand(wanted, gathering = false))

        /** 现在开着的源，和各开过几次。 */
        val running = mutableSetOf<NoiseSource>()
        val starts = mutableMapOf<NoiseSource, Int>()

        /** 传感器送出的每一条和送出的时刻，按先后。 */
        val sent = mutableListOf<Pair<NoiseInput, Long>>()

        /** 收到的每一批和收到的时刻。 */
        val batches = mutableListOf<Pair<List<TimedInput>, Long>>()

        val received: List<TimedInput> get() = batches.flatMap { it.first }

        fun now(): Long = scheduler.currentTime * 1_000_000

        private fun readings(source: NoiseSource, periodMillis: Long): Flow<NoiseInput> = flow {
            running += source
            starts[source] = (starts[source] ?: 0) + 1
            try {
                while (true) {
                    val input = NoiseInput.Extra(source, intArrayOf(sent.size))
                    sent += input to now()
                    emit(input)
                    delay(periodMillis)
                }
            } finally {
                running -= source
            }
        }

        init {
            val sources = mapOf(
                NoiseSource.ACCELEROMETER to readings(NoiseSource.ACCELEROMETER, 3),
                NoiseSource.LIGHT to readings(NoiseSource.LIGHT, 7),
            )
            scope.backgroundScope.launch {
                noiseIntake(sources, demand, ::now, StandardTestDispatcher(scheduler)).collect { batches += it to now() }
            }
            scope.runCurrent()
        }
    }

    @Test
    fun `only the sources still asked for stay open`() = runTest {
        val rig = Rig(this, setOf(accelerometer, light))
        assertEquals(setOf(accelerometer, light), rig.running)

        // 一个攒满了：关掉它，另一个没断过
        rig.demand.value = NoiseDemand(setOf(light), gathering = false)
        runCurrent()
        assertEquals(setOf(light), rig.running)
        assertEquals(1, rig.starts[light])

        // 都满了：全关，手上剩的一批交掉以后再也没有动静
        rig.demand.value = NoiseDemand(emptySet(), gathering = false)
        runCurrent()
        assertTrue(rig.running.isEmpty())
        advanceTimeBy(100)
        runCurrent()
        val quiet = rig.batches.size
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(quiet, rig.batches.size)

        // 抽走一次又要
        rig.demand.value = NoiseDemand(setOf(accelerometer, light), gathering = false)
        runCurrent()
        assertEquals(setOf(accelerometer, light), rig.running)
    }

    @Test
    fun `batches keep every reading in order with its arrival time`() = runTest {
        val rig = Rig(this, setOf(accelerometer, light))
        advanceTimeBy(1_000)
        runCurrent()
        rig.demand.value = NoiseDemand(emptySet(), gathering = false)
        advanceTimeBy(100)
        runCurrent()

        val received = rig.received
        assertEquals(rig.sent.size, received.size)
        rig.sent.zip(received).forEach { (sent, got) ->
            assertSame(sent.first, got.input)
            assertEquals(sent.second, got.atNanos)
        }
        // 一秒最多三十来批，不是一条一批
        assertTrue("${rig.batches.size} 批", rig.batches.size in 25..36)
        // 每条最多压 30 毫秒
        rig.batches.forEach { (batch, at) -> assertTrue(at - batch.first().atNanos <= 30_000_000) }
    }

    @Test
    fun `ticks come only while gathering and not before a result is possible`() = runTest {
        val rig = Rig(this, emptySet())
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(rig.batches.isEmpty())

        val pressed = rig.now()
        rig.demand.value = NoiseDemand(emptySet(), gathering = true)
        advanceTimeBy(900)
        runCurrent()
        assertTrue(rig.batches.isEmpty())
        advanceTimeBy(200)
        runCurrent()
        assertTrue(rig.received.isNotEmpty())
        assertTrue(rig.received.all { it.input === NoiseInput.Tick })
        val first = rig.received.first().atNanos - pressed
        assertTrue(first in NoiseParams.MIN_GATHER_NANOS..NoiseParams.MIN_GATHER_NANOS + 20_000_000)

        rig.demand.value = NoiseDemand(emptySet(), gathering = false)
        runCurrent()
        val quiet = rig.batches.size
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(quiet, rig.batches.size)
    }

    @Test
    fun `ticks go in between the readings and nothing is lost`() = runTest {
        val rig = Rig(this, emptySet())
        rig.demand.value = NoiseDemand(setOf(accelerometer), gathering = true)
        advanceTimeBy(2_000)
        runCurrent()
        val times = rig.received.map { it.atNanos }
        assertEquals(times.sorted(), times)
        assertTrue(rig.received.any { it.input === NoiseInput.Tick })
        val readings = rig.received.map { it.input }.filter { it !== NoiseInput.Tick }
        assertEquals(rig.sent.map { it.first }.take(readings.size), readings)
        // 没交的只有正在攒的那一批
        assertTrue(rig.sent.size - readings.size <= 11)
    }
}
