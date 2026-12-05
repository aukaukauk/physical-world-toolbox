package dev.toolbox.feature.irremote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IrCountdownTest {

    @Test
    fun `ticks right away, then on every whole second left, then zero at the deadline`() = runTest {
        val times = mutableListOf<Long>()
        val remaining = mutableListOf<Long>()
        tickUntil(2_500, nowMillis = { testScheduler.currentTime }) {
            times += testScheduler.currentTime
            remaining += it
        }
        assertEquals(listOf(0L, 500L, 1_500L, 2_500L), times)
        assertEquals(listOf(2_500L, 2_000L, 1_000L, 0L), remaining)
        assertEquals(2_500L, testScheduler.currentTime)
    }

    @Test
    fun `a deadline in the past reports zero once and returns`() = runTest {
        val remaining = mutableListOf<Long>()
        tickUntil(-300, nowMillis = { testScheduler.currentTime }) { remaining += it }
        assertEquals(listOf(0L), remaining)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `whole seconds left are rounded up`() {
        assertEquals(0L, countdownSeconds(0))
        assertEquals(1L, countdownSeconds(1))
        assertEquals(1L, countdownSeconds(1_000))
        assertEquals(3L, countdownSeconds(2_500))
        assertEquals(0L, countdownSeconds(-40))
    }

    @Test
    fun `clock text pads seconds and pads minutes only when there are hours`() {
        assertEquals("0:00", formatClock(0))
        assertEquals("0:05", formatClock(5))
        assertEquals("2:25", formatClock(145))
        assertEquals("59:59", formatClock(3_599))
        assertEquals("1:00:00", formatClock(3_600))
        assertEquals("1:02:05", formatClock(3_725))
        assertEquals("0:00", formatClock(-3))
    }
}
