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
}
