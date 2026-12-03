package dev.toolbox.core.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.take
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
class FramePacingTest {

    /** 收集 perFrame 的输出，记下每个值发出时的虚拟时间（毫秒）。 */
    private fun TestScope.paced(src: MutableSharedFlow<Int>, frames: FrameClock): MutableList<Pair<Long, Int>> {
        val out = mutableListOf<Pair<Long, Int>>()
        backgroundScope.launch { src.perFrame(frames).collect { out += testScheduler.currentTime to it } }
        runCurrent()
        return out
    }

    @Test
    fun `a source faster than the screen is cut to one value per frame, always the newest`() = runTest {
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 64)
        val out = paced(src, TestFrameClock(testScheduler, periodMillis = 10))
        // 500 Hz：每 2 ms 一条，共 100 ms；帧是 10 ms 一帧
        for (i in 0 until 50) {
            src.tryEmit(i)
            advanceTimeBy(2)
        }
        advanceTimeBy(30)
        runCurrent()
        // 第一条立即发；之后每帧一条（100 ms 是十帧）
        assertTrue("got ${out.size}", out.size in 10..12)
        assertEquals(0L to 0, out.first())
        assertTrue(out.drop(1).all { it.first % 10 == 0L })
        assertEquals(out.size, out.map { it.first }.distinct().size)
        // 合并只丢中间值，不乱序，最后一条一定发出
        assertTrue(out.zipWithNext().all { (a, b) -> b.second > a.second })
        assertEquals(49, out.last().second)
    }

    @Test
    fun `a source slower than the screen passes every value through without delay`() = runTest {
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 64)
        val out = paced(src, TestFrameClock(testScheduler, periodMillis = 10))
        // 20 Hz：比帧慢，每条都在到达的那一刻发出
        for (i in 0 until 4) {
            src.tryEmit(i)
            advanceTimeBy(50)
        }
        runCurrent()
        assertEquals(listOf(0L to 0, 50L to 1, 100L to 2, 150L to 3), out)
    }

    @Test
    fun `the last value of a burst is never lost`() = runTest {
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 64)
        val out = paced(src, TestFrameClock(testScheduler, periodMillis = 10))
        src.tryEmit(1)
        src.tryEmit(2)
        src.tryEmit(3)
        advanceTimeBy(25)
        runCurrent()
        assertTrue(out.size <= 2)
        assertEquals(3, out.last().second)
        // 之后没有新值就不再发
        advanceTimeBy(100)
        runCurrent()
        assertTrue(out.size <= 2)
    }

    @Test
    fun `screens faster than 120 Hz are refreshed every other frame`() = runTest {
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 128)
        // 约 144 Hz：7 ms 一帧，比 120 Hz 的下限（7.5 ms）还短
        val out = paced(src, TestFrameClock(testScheduler, periodMillis = 7))
        for (i in 0 until 70) {
            src.tryEmit(i)
            advanceTimeBy(1)
        }
        advanceTimeBy(30)
        runCurrent()
        val gaps = out.map { it.first }.zipWithNext { a, b -> b - a }
        // 第一条立即发、接着是第一帧；之后每两帧（14 ms）一次，不会超过 120 Hz
        assertTrue("gaps $gaps", gaps.drop(1).all { it >= 14 })
        assertEquals(69, out.last().second)
    }

    @Test
    fun `the cap sits just under one 120 Hz frame`() {
        assertEquals(120, MAX_REFRESH_HZ)
        // 120 Hz 的帧（8.33 ms）都放行，144 Hz 的帧（6.94 ms）不放行
        assertTrue(MIN_FRAME_INTERVAL_NANOS in 6_944_445L..8_333_333L)
    }

    @Test
    fun `frame ticks follow the frame clock, at most 120 a second`() = runTest {
        val ticks = frameTicks(TestFrameClock(testScheduler, periodMillis = 8)).take(3).toList()
        assertEquals(listOf(8_000_000L, 16_000_000L, 24_000_000L), ticks)
        // 7 ms 一帧的屏幕：隔一帧一次
        val fast = frameTicks(TestFrameClock(testScheduler, periodMillis = 7)).take(3).toList()
        assertEquals(listOf(14_000_000L, 14_000_000L), fast.zipWithNext { a, b -> b - a })
    }
}
