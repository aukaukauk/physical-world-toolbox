package dev.toolbox.core.camera

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LightPulsesTest {

    private fun TestScope.nowNanos(): Long = testScheduler.currentTime * 1_000_000L

    @Test
    fun periodicEdgesAreComputedFromIndexNotAccumulated() {
        val period = 1e9 / 7.0 // 7 Hz，周期不是整数纳秒
        val on = period * 0.3
        val edges = periodicEdges(period, on).take(6).toList()
        assertEquals(LightEdge(0, true, 0), edges[0])
        assertEquals(LightEdge(Math.round(on), false, 0), edges[1])
        assertEquals(LightEdge(Math.round(period), true, 1), edges[2])
        // 第一百万个周期仍然精确：round(k × P)，不是 k 次 round(P) 相加
        val far = periodicEdges(period, on).drop(2_000_000).first()
        assertEquals(Math.round(1_000_000 * period), far.atNanos)
    }

    @Test
    fun runnerDoesNotDriftOverLongRuns() = runTest {
        val period = 1e9 / 7.0
        val edges = periodicEdges(period, period / 2).take(20_000).iterator()
        var worst = 0L
        var count = 0
        val start = nowNanos()
        runLightEdges(edges, nowNanos = { nowNanos() }, startNanos = start) { e ->
            val late = nowNanos() - (start + e.atNanos)
            assertTrue("边沿提前了 $late ns", late >= 0)
            worst = maxOf(worst, late)
            count++
            delay(3) // 模拟每次开关灯花 3 ms
        }
        assertEquals(20_000, count)
        // 每个边沿最多晚 1 ms（delay 的毫秒取整），跑了约 24 分钟也不累积
        assertTrue("最晚 $worst ns", worst <= 1_000_000L)
    }

    @Test
    fun lateEdgesAreSkippedWhenToleranceGiven() = runTest {
        // 10 ms 周期，但每次开关要 25 ms：跟不上，超过容忍的边沿跳过，不连着补闪
        val edges = periodicEdges(10e6, 5e6).take(200).iterator()
        var applied = 0
        var offs = 0
        val start = nowNanos()
        val skipped = runLightEdges(edges, nowNanos = { nowNanos() }, startNanos = start, lateToleranceNanos = 2_000_000L) { e ->
            val late = nowNanos() - (start + e.atNanos)
            // 亮灯边沿晚了就跳过；灭灯边沿再晚也要执行
            if (e.on) assertTrue("晚了 $late ns 还在亮灯", late <= 3_000_000L) else offs++
            applied++
            delay(25)
        }
        assertEquals(200, applied + skipped)
        assertEquals(100, offs)
        assertTrue(skipped > 50)
    }

    @Test
    fun withoutToleranceEveryEdgeRunsEvenIfLate() = runTest {
        val edges = (0 until 10).map { LightEdge(it * 1_000_000L, it % 2 == 0, it) }.iterator()
        val seen = mutableListOf<Int>()
        val skipped = runLightEdges(edges, nowNanos = { nowNanos() }) { e ->
            seen += e.index
            delay(5)
        }
        assertEquals(0, skipped)
        assertEquals((0 until 10).toList(), seen)
    }

    @Test
    fun delayCanResumeLateButOffAndMorseStillRun() = runTest {
        for (late in listOf(2_000_000L, 2_000_001L, 30_000_000L)) {
            for (tolerance in listOf(2_000_000L, Long.MAX_VALUE)) {
                val due = 10_000_000L
                var first = true
                val received = ArrayList<Boolean>()
                val skipped = runLightEdges(
                    listOf(LightEdge(due, true), LightEdge(due + 2_000_000L, false)).iterator(),
                    nowNanos = { if (first) { first = false; 9_000_000L } else due + late },
                    startNanos = 0L, lateToleranceNanos = tolerance,
                ) { received.add(it.on) }
                assertEquals(if (late > tolerance) 1 else 0, skipped)
                assertEquals(if (late > tolerance) listOf(false) else listOf(true, false), received)
            }
        }
    }

    @Test
    fun cancellingStopsImmediately() = runTest {
        var applied = 0
        val job = launch {
            runLightEdges(periodicEdges(100e6, 50e6).iterator(), nowNanos = { nowNanos() }) { applied++ }
        }
        advanceTimeBy(1_000)
        runCurrent()
        job.cancel()
        val before = applied
        advanceTimeBy(10_000)
        assertEquals(before, applied)
        // 1 秒 = 10 个周期 = 20 个边沿（含第 0 个和第 1 秒那一个）
        assertTrue(before in 20..21)
    }
}
