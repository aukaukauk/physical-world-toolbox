package dev.toolbox.core.source

import dev.toolbox.core.measure.OneEuroFilter
import dev.toolbox.core.measure.OneEuroParams
import dev.toolbox.core.measure.OneEuroState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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
class SmoothPerFrameTest {

    /** beta = 0：就是 1 Hz 的一阶低通，好算。 */
    private val params = OneEuroParams(minCutoffHz = 1f, beta = 0f, settleTolerance = 1e-3f)

    private fun TestScope.virtualNanos(): () -> Long = { testScheduler.currentTime * 1_000_000L }

    /** 收集平滑后的输出，记下每次发出时的虚拟时间（毫秒）。60 Hz 的屏幕：16 ms 一帧。 */
    private fun TestScope.collect(
        src: Flow<Float>,
        newSmoother: () -> Smoother<Float, OneEuroState> = oneEuro(params) { it },
    ): MutableList<Pair<Long, SmoothedFrame<OneEuroState>>> {
        val out = mutableListOf<Pair<Long, SmoothedFrame<OneEuroState>>>()
        val frames = TestFrameClock(testScheduler, periodMillis = 16)
        backgroundScope.launch {
            src.smoothPerFrame(newSmoother, frames, virtualNanos()).collect { out += testScheduler.currentTime to it }
        }
        runCurrent()
        return out
    }

    @Test
    fun `every reading goes into the filter, results come out at most once per frame`() = runTest {
        var updates = 0
        val src = MutableSharedFlow<Float>(extraBufferCapacity = 64)
        val out = collect(src) {
            val filter = OneEuroFilter(params)
            Smoother { v, t ->
                updates++
                filter.update(v, t)
            }
        }
        // 500 Hz，100 ms
        for (i in 0 until 50) {
            src.tryEmit(i.toFloat())
            advanceTimeBy(2)
        }
        advanceTimeBy(40)
        runCurrent()
        // 滤波器一条不落；发出去的按帧（第一条立即发，之后每帧最多一次）
        assertEquals(50, updates)
        val times = out.map { it.first }
        assertEquals(0L, times.first())
        assertTrue("times $times", times.drop(1).all { it % 16 == 0L })
        assertEquals(times.size, times.distinct().size)
        // 文字按发出那一刻求值
        assertTrue(out.all { (ms, f) -> f.nanos == ms * 1_000_000L })
    }

    @Test
    fun `after the last reading it keeps refreshing until the output settles, then goes quiet`() = runTest {
        val src = MutableSharedFlow<Float>(extraBufferCapacity = 8)
        val out = collect(src)
        src.tryEmit(0f)
        advanceTimeBy(100)
        runCurrent()
        // 第一条读数本身就停稳了：发一次就不再占帧
        assertEquals(1, out.size)

        // 「变了才报」：跳到 1，之后没有读数
        src.tryEmit(1f)
        advanceTimeBy(3_000)
        runCurrent()
        val after = out.drop(1)
        // 1 Hz 的低通走到 0.1% 以内要 1.1 秒左右，期间每帧都发
        assertTrue("got ${after.size}", after.size in 60..80)
        // 新读数到来时立即发；之后每帧一次
        assertEquals(100L, after.first().first)
        assertTrue(after.map { it.first }.zipWithNext().drop(1).all { (a, b) -> b - a == 16L })
        val values = after.map { (_, f) -> f.state.at(f.nanos) }
        assertTrue(values.zipWithNext().all { (a, b) -> b > a })
        assertEquals(1f, values.last(), 1.5e-3f)

        // 停稳以后不再发
        val count = out.size
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(count, out.size)
    }

    @Test
    fun `the flow ends after its source ends and the output settles`() = runTest {
        val frames = TestFrameClock(testScheduler, periodMillis = 16)
        val out = flowOf(0f, 1f).smoothPerFrame(oneEuro(params) { it }, frames, virtualNanos()).toList()
        val last = out.last()
        assertEquals(1f, last.state.at(last.nanos), 1.5e-3f)
    }

    @Test
    fun `readings the selector cannot use are skipped`() = runTest {
        val src = MutableSharedFlow<Float>(extraBufferCapacity = 8)
        val out = collect(src, oneEuro(params) { it.takeIf { v -> v >= 0f } })
        src.tryEmit(-1f)
        runCurrent()
        // 还没有可用的读数：什么也不发
        assertTrue(out.isEmpty())
        src.tryEmit(2f)
        runCurrent()
        assertEquals(2f, out.single().second.state.value, 0f)
    }
}
