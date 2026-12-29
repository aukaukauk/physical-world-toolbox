package dev.toolbox.core.source

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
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
    private fun TestScope.paced(
        src: MutableSharedFlow<Int>,
        frames: FrameClock,
        maxHz: Int = MAX_REFRESH_HZ,
    ): MutableList<Pair<Long, Int>> {
        val out = mutableListOf<Pair<Long, Int>>()
        backgroundScope.launch { src.perFrame(frames, maxHz).collect { out += testScheduler.currentTime to it } }
        runCurrent()
        return out
    }

    @Test
    fun `a source faster than the screen is cut to one value per frame, always the newest`() = runTest {
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 64)
        // 60 Hz 的屏幕：16 ms 一帧，每帧都放行
        val out = paced(src, TestFrameClock(testScheduler, periodMillis = 16))
        // 500 Hz：每 2 ms 一条，共 100 ms
        for (i in 0 until 50) {
            src.tryEmit(i)
            advanceTimeBy(2)
        }
        advanceTimeBy(40)
        runCurrent()
        // 第一条立即发；之后每帧一条（100 ms 是六帧）
        assertTrue("got ${out.size}", out.size in 6..9)
        assertEquals(0L to 0, out.first())
        assertTrue(out.drop(1).all { it.first % 16 == 0L })
        assertEquals(out.size, out.map { it.first }.distinct().size)
        // 合并只丢中间值，不乱序，最后一条一定发出
        assertTrue(out.zipWithNext().all { (a, b) -> b.second > a.second })
        assertEquals(49, out.last().second)
    }

    @Test
    fun `a source slower than the screen passes every value through without delay`() = runTest {
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 64)
        val out = paced(src, TestFrameClock(testScheduler, periodMillis = 16))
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
        val out = paced(src, TestFrameClock(testScheduler, periodMillis = 16))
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
    fun `screens faster than 60 Hz are refreshed at most 60 times a second`() = runTest {
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 128)
        // 120 Hz：8 ms 一帧，隔一帧刷新一次
        val out = paced(src, TestFrameClock(testScheduler, periodMillis = 8))
        for (i in 0 until 70) {
            src.tryEmit(i)
            advanceTimeBy(1)
        }
        advanceTimeBy(40)
        runCurrent()
        val gaps = out.map { it.first }.zipWithNext { a, b -> b - a }
        // 第一条立即发、接着是第一帧；之后每两帧（16 ms）一次
        assertTrue("gaps $gaps", gaps.drop(1).all { it == 16L })
        assertEquals(69, out.last().second)
    }

    @Test
    fun `the cap sits just under one 60 Hz frame`() {
        assertEquals(60, MAX_REFRESH_HZ)
        // 60 Hz 的帧（16.67 ms）都放行，120 Hz 的帧（8.33 ms）不放行
        assertTrue(MIN_FRAME_INTERVAL_NANOS in 8_333_334L..16_666_666L)
        assertEquals(MIN_FRAME_INTERVAL_NANOS, minFrameIntervalNanos(MAX_REFRESH_HZ))
        // 列表页 10 Hz：100 ms 的 90%
        assertEquals(10, LIST_REFRESH_HZ)
        assertEquals(90_000_000L, minFrameIntervalNanos(LIST_REFRESH_HZ))
    }

    @Test
    fun `frame ticks follow the frame clock, at most 60 a second`() = runTest {
        val ticks = frameTicks(TestFrameClock(testScheduler, periodMillis = 16)).take(3).toList()
        assertEquals(listOf(16_000_000L, 32_000_000L, 48_000_000L), ticks)
        // 8 ms 一帧的屏幕：隔一帧一次
        val fast = frameTicks(TestFrameClock(testScheduler, periodMillis = 8)).take(3).toList()
        assertEquals(listOf(16_000_000L, 16_000_000L), fast.zipWithNext { a, b -> b - a })
        // 7 ms 一帧（约 144 Hz）：隔两帧一次（48 Hz）
        val faster = frameTicks(TestFrameClock(testScheduler, periodMillis = 7)).take(3).toList()
        assertEquals(listOf(21_000_000L, 21_000_000L), faster.zipWithNext { a, b -> b - a })
    }

    @Test
    fun `list pages refresh ten times a second and sleep between refreshes`() = runTest {
        var awaited = 0
        val frames = TestFrameClock(testScheduler, periodMillis = 8)
        val counting = FrameClock { awaited++; frames.awaitFrame() }
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 128)
        val out = paced(src, counting, maxHz = LIST_REFRESH_HZ)
        // 60 Hz 的读数，120 Hz 的屏幕，一秒
        for (i in 0 until 60) {
            src.tryEmit(i)
            advanceTimeBy(16)
        }
        runCurrent()
        val gaps = out.map { it.first }.zipWithNext { a, b -> b - a }
        assertTrue("got ${out.size}", out.size in 10..12)
        // 第一条立即发，第二条在第一帧之后到达也立即发；之后两次刷新之间至少 90 ms（帧间隔 96 ms）
        assertTrue("gaps $gaps", gaps.drop(2).all { it >= 90 })
        // 不在中间的每一帧都醒：一秒 120 帧，只等了不到一半
        assertTrue("awaited $awaited frames", awaited < 60)
    }

    @Test
    fun `beats of one rate land on the same grid whenever they start`() {
        val interval = minFrameIntervalNanos(LIST_REFRESH_HZ)
        // 三路在不同的时刻开始，十拍以后还在同一刻
        val beats = listOf(3_000_001L, 41_234_567L, 99_999_999L).map { start ->
            var last = nextBeat(start, NO_FRAME, interval)
            assertTrue("first beat after $start is $last", last - start in 1..100_000_000L)
            repeat(10) {
                // 每拍的活要干一会儿
                val next = nextBeat(last + 7_000_000L, last, interval)
                assertEquals(100_000_000L, next - last)
                last = next
            }
            last
        }
        assertEquals(1, beats.distinct().size)
    }

    @Test
    fun `a late beat waits for the next grid point instead of catching up`() {
        val interval = minFrameIntervalNanos(LIST_REFRESH_HZ)
        // 上一拍在 100 ms，干了 230 ms 才回来：下一拍是 400 ms，不是马上
        assertEquals(400_000_000L, nextBeat(330_000_000L, 100_000_000L, interval))
        // 正好卡在格点上：算下一个，不会原地再来一次
        assertEquals(500_000_000L, nextBeat(400_000_000L, 300_000_000L, interval))
        // 时钟的零点是随便定的，负数也一样
        assertEquals(-200_000_000L, nextBeat(-290_000_000L, -300_000_000L, interval))
    }

    @Test
    fun `sixty beats a second stay evenly spaced`() {
        var last = nextBeat(5_000_000L, NO_FRAME, MIN_FRAME_INTERVAL_NANOS)
        val gaps = List(60) {
            val next = nextBeat(last + 2_000_000L, last, MIN_FRAME_INTERVAL_NANOS)
            (next - last).also { last = next }
        }
        assertEquals(1, gaps.distinct().size)
        assertTrue("gap ${gaps[0]}", gaps[0] in 16_600_000L..16_700_000L)
    }

    /** 和正式运行时一样，几路共用一个拍子。 */
    private class BeatClock(private val frames: FrameClock, private val beat: SharedBeat) : FrameClock {
        override suspend fun awaitFrame() = frames.awaitFrame()
        override suspend fun awaitPacedFrame(lastFrame: Long, minInterval: Long) =
            beat.await(frames, lastFrame, minInterval)
    }

    /** 三路在 [periodMillis] 一帧的屏幕上错开几帧开始，返回稳定以后每一路刷新的时刻。 */
    private fun TestScope.refreshTimes(periodMillis: Long, hz: List<Int> = listOf(60, 60, 60)): List<List<Long>> {
        val beat = SharedBeat()
        val times = hz.mapIndexed { i, maxHz ->
            val out = mutableListOf<Long>()
            backgroundScope.launch {
                frameTicks(BeatClock(TestFrameClock(testScheduler, periodMillis), beat), maxHz).collect { out += testScheduler.currentTime }
            }
            advanceTimeBy(periodMillis * (i + 1) + 1)
            out
        }
        advanceTimeBy(1_000)
        val from = testScheduler.currentTime - 800
        return times.map { t -> t.filter { it >= from } }
    }

    @Test
    fun `readings that refresh together share the same frames`() = runTest {
        for (period in listOf(7L, 8L, 11L, 16L)) {
            val times = refreshTimes(period)
            assertEquals("period $period", times[0], times[1])
            assertEquals("period $period", times[0], times[2])
            // 共用拍子不会比各走各的慢：120 Hz 隔一帧，90 Hz 隔一帧，60 Hz 每帧
            val expected = generateSequence(period) { it + period }.first { it * 1_000_000 >= MIN_FRAME_INTERVAL_NANOS }
            assertTrue("period $period ${times[0]}", times[0].zipWithNext { a, b -> b - a }.all { it == expected })
        }
    }

    @Test
    fun `a slower reading refreshes on frames the faster one already uses`() = runTest {
        // 60、120 Hz 屏上 32 ms 一次；90 Hz 屏上跟着快的那一路每拍都刷新，不会掉到 44 ms 一次
        for ((period, expected) in listOf(8L to 32L, 11L to 22L, 16L to 32L)) {
            // 谁先开始、每一拍谁先排队都一样。录制时小红点也在刷新，快的就有两路
            for (hz in listOf(listOf(60, 30), listOf(30, 60), listOf(60, 60, 30), listOf(30, 60, 60), listOf(60, 30, 60))) {
                val times = refreshTimes(period, hz)
                val slow = times[hz.indexOf(30)]
                val fast = times[hz.indexOf(60)]
                assertTrue("period $period $hz", slow.isNotEmpty() && fast.containsAll(slow))
                assertTrue("period $period $hz $slow", slow.zipWithNext { a, b -> b - a }.all { it == expected })
            }
        }
    }

    @Test
    fun `a slower reading keeps its own pace when it is alone`() = runTest {
        for ((period, expected) in listOf(8L to 32L, 11L to 33L, 16L to 32L)) {
            val slow = refreshTimes(period, listOf(30)).single()
            assertTrue("period $period $slow", slow.size > 20 && slow.zipWithNext { a, b -> b - a }.all { it == expected })
        }
    }

    /** 数字和曲线吃的是同一路读数时，不管读数比拍子快还是慢，都画进同一帧，不会一个先画、一个再补一帧。 */
    @Test
    fun `two readings of one source are drawn in the same frames at any refresh rate`() = runTest {
        for (period in listOf(8L, 11L, 16L)) for (every in listOf(10L, 20L, 40L)) {
            val beat = SharedBeat()
            val src = MutableSharedFlow<Int>(extraBufferCapacity = 64)
            val drawn = List(2) { mutableListOf<Long>() }
            val jobs = drawn.map { frames ->
                // 写进状态以后，下一帧画出来
                backgroundScope.launch {
                    src.perFrame(BeatClock(TestFrameClock(testScheduler, period), beat))
                        .collect { frames += (testScheduler.currentTime / period + 1) * period }
                }
            }
            advanceTimeBy(3)
            for (i in 0 until 100) {
                src.tryEmit(i)
                advanceTimeBy(every)
                runCurrent()
            }
            assertEquals("period $period every $every", drawn[0], drawn[1])
            // 一条读数最多画一帧，也不超过每秒 60 帧
            assertTrue("period $period every $every", drawn[0].distinct().size <= minOf(100, (100 * every / 15).toInt()))
            jobs.forEach { it.cancel() }
        }
    }

    /** 曲线在按 [periodMillis] 一帧滚动（[driven]）时，跟着它的下一帧走。 */
    private class ScrollingChart(private val scope: TestScope, private val periodMillis: Long) : DrivenBeat {
        var driven = true
        override fun isDriven() = driven
        override suspend fun follow(lastFrame: Long, minInterval: Long): Long {
            val now = scope.testScheduler.currentTime
            delay(periodMillis - now % periodMillis)
            return scope.testScheduler.currentTime * 1_000_000
        }
    }

    @Test
    fun `slow readings land on the frames of the scrolling chart`() = runTest {
        // 麦克风 50 帧/秒，曲线 22 ms 一帧（90 Hz 隔一帧）
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 64)
        val chart = ScrollingChart(this, periodMillis = 22)
        val out = mutableListOf<Pair<Long, Int>>()
        backgroundScope.launch { src.onBeat(chart).collect { out += testScheduler.currentTime to it } }
        runCurrent()
        for (i in 0 until 50) {
            src.tryEmit(i)
            advanceTimeBy(20)
            runCurrent()
        }
        advanceTimeBy(40)
        runCurrent()
        // 都落在曲线的帧上，一帧最多一次，最后一个一定发出，不乱序
        assertTrue(out.all { it.first % 22 == 0L })
        assertEquals(out.size, out.map { it.first }.distinct().size)
        assertEquals(49, out.last().second)
        assertTrue(out.zipWithNext().all { (a, b) -> b.second > a.second })
        // 最多晚一帧
        assertTrue(out.all { (at, value) -> at - value * 20 <= 22 })
    }

    @Test
    fun `without a scrolling chart readings pass at once`() = runTest {
        val src = MutableSharedFlow<Int>(extraBufferCapacity = 64)
        val chart = ScrollingChart(this, periodMillis = 22).apply { driven = false }
        val out = mutableListOf<Pair<Long, Int>>()
        backgroundScope.launch { src.onBeat(chart).collect { out += testScheduler.currentTime to it } }
        runCurrent()
        for (i in 0 until 5) {
            src.tryEmit(i)
            advanceTimeBy(20)
        }
        runCurrent()
        assertEquals(List(5) { it * 20L to it }, out)
    }

    @Test
    fun `a frame that has already passed is not held back`() {
        val beat = SharedBeat()
        assertTrue(beat.claim(100_000_000L))
        assertTrue(beat.claim(100_000_000L))
        assertTrue(!beat.claim(108_000_000L))
        assertTrue(beat.claim(116_000_000L))
        assertTrue(beat.claim(108_000_000L))
    }
}
