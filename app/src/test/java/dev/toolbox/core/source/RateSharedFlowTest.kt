package dev.toolbox.core.source

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 每个订阅者各要一个采样间隔，硬件按最快的注册（[RateSharedFlow]）。不碰 Android：硬件是假的。 */
@OptIn(ExperimentalCoroutinesApi::class)
class RateSharedFlowTest {

    /** 假硬件：记下每次按什么间隔打开、关闭；打开后发一条读数（就是间隔本身），然后一直开着。 */
    private class FakeHardware {
        val log = mutableListOf<String>()

        fun open(period: Int): Flow<Int> = flow {
            log += "open $period"
            try {
                emit(period)
                awaitCancellation()
            } finally {
                log += "close $period"
            }
        }
    }

    private class Setup(val hardware: FakeHardware, val foreground: MutableStateFlow<Boolean>, val shared: RateSharedFlow<Int>) {
        var stops = 0
    }

    private fun TestScope.setup(): Setup {
        val hardware = FakeHardware()
        val foreground = MutableStateFlow(true)
        lateinit var s: Setup
        val shared = RateSharedFlow(foreground, backgroundScope, isNewer = { _, _ -> true }, onStop = { s.stops++ }) { hardware.open(it) }
        s = Setup(hardware, foreground, shared)
        return s
    }

    /** 带时间的读数；[note] 用来认出时间相同的另一条。 */
    private data class Stamped(val time: Long, val note: String = "")

    /**
     * 假传感器：每次打开是单独的一份注册，[send] 说明一条读数哪几份收到了。换间隔时新的一份什么时候才有读数、
     * 同一条读数哪一份先收到，都由测试说了算。
     */
    private class FakeSensor {
        val log = mutableListOf<String>()

        /** 系统会拒绝的间隔。 */
        val refused = mutableSetOf<Int>()

        /** 注册会卡在系统里的间隔，放行了才知道成不成。 */
        val stuck = mutableMapOf<Int, CompletableDeferred<Unit>>()

        /** 开着的注册，按间隔找。 */
        private val listeners = mutableMapOf<Int, SendChannel<Stamped>>()

        fun open(period: Int): Flow<Stamped> = callbackFlow {
            stuck[period]?.let { withContext(NonCancellable) { it.await() } }
            if (period in refused) {
                log += "refuse $period"
                close()
                awaitClose()
                return@callbackFlow
            }
            log += "open $period"
            listeners[period] = channel
            awaitClose {
                listeners -= period
                log += "close $period"
            }
        }

        fun send(reading: Stamped, vararg to: Int) = to.forEach { listeners.getValue(it).trySend(reading) }

        fun send(time: Long, vararg to: Int) = send(Stamped(time), *to)
    }

    /** 假传感器和它的共享流；[record] 收到的都记在 [got]。 */
    private class Rig(private val scope: TestScope) {
        val sensor = FakeSensor()
        val foreground = MutableStateFlow(true)
        var stops = 0
        val got = mutableListOf<Stamped>()
        val times: List<Long> get() = got.map { it.time }

        private val shared = RateSharedFlow(
            foreground = foreground,
            scope = scope.backgroundScope,
            isNewer = { reading, than -> reading.time > than.time },
            onStop = { stops++ },
            open = sensor::open,
        )

        /** 一路录制，一直在收。 */
        fun record(): Job = subscribe(RECORDING) { got += it }

        /** 打开一个要得更快的页面。 */
        fun open(period: Int): Job = subscribe(period) { }

        fun retry() {
            shared.retry()
            scope.runCurrent()
        }

        private fun subscribe(period: Int, onReading: (Stamped) -> Unit): Job {
            val job = scope.backgroundScope.launch { shared.at(period).collect { onReading(it) } }
            scope.runCurrent()
            return job
        }
    }

    @Test
    fun `the hardware runs at the fastest rate anyone asked for`() = runTest {
        val s = setup()
        val slow = mutableListOf<Int>()
        val slowJob = backgroundScope.launch { s.shared.at(LIST_SENSOR_PERIOD_MICROS).collect { slow += it } }
        runCurrent()
        assertEquals(listOf("open 66667"), s.hardware.log)

        // 详情页打开：换成 60 Hz。先开新的，来了第一条再关旧的；列表页的订阅不中断，接着收到快的读数
        val fastJob = backgroundScope.launch { s.shared.at(SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        assertEquals(listOf("open 66667", "open 16667", "close 66667"), s.hardware.log)
        assertEquals(listOf(66_667, 16_667), slow)
        assertTrue(slowJob.isActive)

        // 详情页关了：回到列表页的间隔，硬件没停过
        fastJob.cancel()
        runCurrent()
        assertEquals(listOf("open 66667", "open 16667", "close 66667", "open 66667", "close 16667"), s.hardware.log)
        assertEquals(0, s.stops)

        // 都走了：关掉，回调一次
        slowJob.cancel()
        runCurrent()
        assertEquals("close 66667", s.hardware.log.last())
        assertEquals(1, s.stops)
    }

    @Test
    fun `subscribers at the same or a slower rate do not re-register`() = runTest {
        val s = setup()
        val a = backgroundScope.launch { s.shared.at(SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        val b = backgroundScope.launch { s.shared.at(SENSOR_PERIOD_MICROS).collect { } }
        val c = backgroundScope.launch { s.shared.at(LIST_SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        a.cancel()
        runCurrent()
        // b 还在，最快的要求没变
        assertEquals(listOf("open 16667"), s.hardware.log)
        b.cancel()
        runCurrent()
        assertEquals(listOf("open 16667", "open 66667", "close 16667"), s.hardware.log)
        c.cancel()
        runCurrent()
        assertEquals("close 66667", s.hardware.log.last())
    }

    @Test
    fun `the background closes the hardware and the foreground reopens it at the fastest rate`() = runTest {
        val s = setup()
        backgroundScope.launch { s.shared.at(LIST_SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        backgroundScope.launch { s.shared.at(SENSOR_PERIOD_MICROS).collect { } }
        runCurrent()
        s.foreground.value = false
        runCurrent()
        assertEquals("close 16667", s.hardware.log.last())
        assertEquals(1, s.stops)
        s.foreground.value = true
        runCurrent()
        assertEquals(
            listOf("open 66667", "open 16667", "close 66667", "close 16667", "open 16667"),
            s.hardware.log,
        )
    }

    @Test
    fun `changing the rate neither loses nor repeats a reading`() = runTest {
        val r = Rig(this)
        r.record()
        r.sensor.send(1, RECORDING)

        // 要得更快的页面打开：新的注册好了，还没有读数，旧的照常在发
        val page = r.open(FAST)
        r.sensor.send(2, RECORDING)
        r.sensor.send(3, RECORDING)
        runCurrent()
        assertEquals(listOf("open $RECORDING", "open $FAST"), r.sensor.log)
        assertEquals(listOf(1L, 2L, 3L), r.times)

        // 新的开始有读数：旧的关掉，两份都收到的只发一次
        r.sensor.send(4, RECORDING, FAST)
        r.sensor.send(5, RECORDING, FAST)
        runCurrent()
        assertEquals(listOf("open $RECORDING", "open $FAST", "close $RECORDING"), r.sensor.log)
        r.sensor.send(6, FAST)
        runCurrent()
        assertEquals((1L..6L).toList(), r.times)

        // 页面关了，换回来。这回新的先收到 9，旧的那份慢一步：新的没赶上的 7、8 也要发出去
        page.cancel()
        runCurrent()
        r.sensor.send(9, RECORDING)
        for (time in 7L..9L) r.sensor.send(time, FAST)
        r.sensor.send(10, RECORDING)
        runCurrent()
        assertEquals("close $FAST", r.sensor.log.last())
        assertEquals((1L..10L).toList(), r.times)
        assertEquals(0, r.stops)
    }

    @Test
    fun `a reading sent again for a new accuracy is kept`() = runTest {
        val r = Rig(this)
        r.record()
        val again = "精度变了"
        r.sensor.send(1, RECORDING)
        r.sensor.send(Stamped(1, again), RECORDING)
        runCurrent()

        r.open(FAST)
        r.sensor.send(2, RECORDING, FAST)
        r.sensor.send(3, FAST)
        r.sensor.send(Stamped(3, again), FAST)
        r.sensor.send(4, FAST)
        runCurrent()
        assertEquals(listOf(Stamped(1), Stamped(1, again), Stamped(2), Stamped(3), Stamped(3, again), Stamped(4)), r.got)
    }

    @Test
    fun `a new registration that stays silent takes over after a while`() = runTest {
        val r = Rig(this)
        r.record()
        r.sensor.send(1, RECORDING)
        r.open(FAST)
        advanceTimeBy(HANDOVER_TIMEOUT_MILLIS - 1)
        runCurrent()
        r.sensor.send(2, RECORDING)
        runCurrent()
        assertEquals(listOf("open $RECORDING", "open $FAST"), r.sensor.log)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("open $RECORDING", "open $FAST", "close $RECORDING"), r.sensor.log)

        // 晚来的第一条是发过的那条，不重复；读数变了照常发
        r.sensor.send(2, FAST)
        r.sensor.send(3, FAST)
        runCurrent()
        assertEquals(listOf(1L, 2L, 3L), r.times)
    }

    @Test
    fun `a refused registration closes the old one too`() = runTest {
        val r = Rig(this)
        r.record()
        r.sensor.send(1, RECORDING)
        r.sensor.refused += FAST
        val page = r.open(FAST)
        assertEquals(listOf("open $RECORDING", "refuse $FAST", "close $RECORDING"), r.sensor.log)
        assertEquals(listOf(1L), r.times)
        assertEquals(0, r.stops)

        // 要求再变时重新打开，从头开始：补发的旧读数也要
        page.cancel()
        runCurrent()
        assertEquals("open $RECORDING", r.sensor.log.last())
        r.sensor.send(1, RECORDING)
        runCurrent()
        assertEquals(listOf(1L, 1L), r.times)
    }

    @Test
    fun `a retry opens what was refused and leaves what is open alone`() = runTest {
        val r = Rig(this)
        r.sensor.refused += FAST
        r.record()
        r.sensor.send(1, RECORDING)
        r.open(FAST)
        r.sensor.log.clear()

        r.retry()
        assertEquals(listOf("refuse $FAST"), r.sensor.log)

        // 系统又肯了：页面一直开着，也没有人重新订阅。补发的旧读数照样发出去
        r.sensor.refused -= FAST
        r.retry()
        assertEquals(listOf("refuse $FAST", "open $FAST"), r.sensor.log)
        r.sensor.send(1, FAST)
        r.sensor.send(2, FAST)
        r.retry()
        r.sensor.send(3, FAST)
        runCurrent()
        assertEquals(listOf("refuse $FAST", "open $FAST"), r.sensor.log)
        assertEquals(listOf(1L, 1L, 2L, 3L), r.times)
        assertEquals(0, r.stops)
    }

    @Test
    fun `a retry with nobody listening opens nothing`() = runTest {
        val r = Rig(this)
        r.retry()
        assertEquals(emptyList<String>(), r.sensor.log)
        r.record()
        assertEquals(listOf("open $RECORDING"), r.sensor.log)
    }

    @Test
    fun `another change while waiting drops the registration still being waited for`() = runTest {
        val r = Rig(this)
        r.record()
        r.sensor.send(1, RECORDING)
        r.open(FAST)
        r.open(FASTER)
        r.sensor.send(2, RECORDING)
        runCurrent()
        assertEquals(listOf("open $RECORDING", "open $FAST", "close $FAST", "open $FASTER"), r.sensor.log)
        assertEquals(listOf(1L, 2L), r.times)

        r.sensor.send(3, RECORDING, FASTER)
        r.sensor.send(4, FASTER)
        runCurrent()
        assertEquals("close $RECORDING", r.sensor.log.last())
        assertEquals(listOf(1L, 2L, 3L, 4L), r.times)
    }

    @Test
    fun `changing back while waiting keeps the registration that is still open`() = runTest {
        val r = Rig(this)
        r.record()
        r.sensor.send(1, RECORDING)
        r.open(FAST).cancel()
        runCurrent()
        // 之后也不会再换过去
        advanceTimeBy(HANDOVER_TIMEOUT_MILLIS * 2)
        runCurrent()
        assertEquals(listOf("open $RECORDING", "open $FAST", "close $FAST"), r.sensor.log)
        r.sensor.send(2, RECORDING)
        runCurrent()
        assertEquals(listOf(1L, 2L), r.times)
    }

    @Test
    fun `a registration refused after it was dropped is not overlooked`() = runTest {
        // 注册卡在系统里的时候又换了回来，这时才知道它被拒绝：状态已经是读不到数，所以旧的也关掉，重新打开
        val r = Rig(this)
        r.record()
        val answer = CompletableDeferred<Unit>()
        r.sensor.stuck[FAST] = answer
        r.sensor.refused += FAST
        r.open(FAST).cancel()
        runCurrent()
        assertEquals(listOf("open $RECORDING"), r.sensor.log)
        answer.complete(Unit)
        runCurrent()
        assertEquals(listOf("open $RECORDING", "refuse $FAST", "close $RECORDING", "open $RECORDING"), r.sensor.log)
        r.sensor.send(1, RECORDING)
        runCurrent()
        assertEquals(listOf(1L), r.times)
    }

    @Test
    fun `everyone leaving in the middle of a change closes both`() = runTest {
        val r = Rig(this)
        val recording = r.record()
        val page = r.open(FAST)
        r.sensor.log.clear()
        recording.cancel()
        page.cancel()
        runCurrent()
        assertEquals(listOf("close $RECORDING", "close $FAST"), r.sensor.log.sorted())
        assertEquals(1, r.stops)
    }

    @Test
    fun `the background closes both in the middle of a change and the foreground opens only the fastest`() = runTest {
        val r = Rig(this)
        r.record()
        r.open(FAST)
        r.sensor.log.clear()
        r.foreground.value = false
        runCurrent()
        assertEquals(listOf("close $RECORDING", "close $FAST"), r.sensor.log.sorted())
        assertEquals(1, r.stops)

        r.sensor.log.clear()
        r.foreground.value = true
        runCurrent()
        assertEquals(listOf("open $FAST"), r.sensor.log)
    }

    @Test
    fun `a restart passes on the old reading it begins with`() = runTest {
        // 光线这类传感器一注册就补发最近一次变化，时间戳还是原来的
        val r = Rig(this)
        val recording = r.record()
        r.sensor.send(1, RECORDING)
        runCurrent()
        recording.cancel()
        runCurrent()
        r.record()
        r.sensor.send(1, RECORDING)
        runCurrent()
        assertEquals(listOf(1L, 1L), r.times)

        r.foreground.value = false
        runCurrent()
        r.foreground.value = true
        runCurrent()
        r.sensor.send(1, RECORDING)
        runCurrent()
        assertEquals(listOf(1L, 1L, 1L), r.times)
    }

    /** app 里这些协程都在传感器线程上；换成好几条线程，也不能乱序、不能漏、不能重复。 */
    @Test
    fun `readings stay complete and in order on several threads`() = runBlocking(Dispatchers.Default) {
        val sharing = Job(coroutineContext.job)
        val listeners = mutableListOf<SendChannel<Long>>()
        val opened = AtomicInteger()
        val shared = RateSharedFlow(MutableStateFlow(true), this + sharing, isNewer = { a, b -> a > b }) { _ ->
            callbackFlow {
                opened.incrementAndGet()
                synchronized(listeners) { listeners += channel }
                awaitClose { synchronized(listeners) { listeners -= channel } }
            }.buffer(Channel.UNLIMITED)
        }
        val got = mutableListOf<Long>()
        val latest = AtomicLong()
        val recording = launch {
            shared.at(RECORDING).collect {
                got += it
                latest.set(it)
            }
        }
        // 传感器：每条读数，开着的几份都收到；录制没跟上时等一等
        val sensor = launch {
            var time = 0L
            while (true) {
                synchronized(listeners) {
                    if (listeners.isNotEmpty()) time++
                    listeners.forEach { it.trySend(time) }
                }
                do yield() while (time - latest.get() > 32)
            }
        }
        withTimeout(30_000) {
            val random = Random(1)
            suspend fun letSomePass() {
                val until = latest.get() + random.nextInt(12)
                while (latest.get() < until) yield()
            }
            repeat(300) {
                val page = launch { shared.at(FAST).collect { } }
                letSomePass()
                page.cancelAndJoin()
                letSomePass()
            }
        }
        recording.cancelAndJoin()
        sensor.cancelAndJoin()
        sharing.cancelAndJoin()
        got.zipWithNext { earlier, later -> assertEquals(earlier + 1, later) }
        assertTrue("${opened.get()} 次", opened.get() > 100)
        assertTrue(listeners.isEmpty())
    }

    /** 传感器用的比较（[isNewerReading]）。 */
    @Test
    fun `sensor readings are told apart by time and then by value`() {
        fun reading(time: Long, vararg values: Float) = SensorReading(values, time, SensorAccuracy.HIGH, null)
        val last = reading(10, 1f, 2f)
        for (private in listOf(false, true)) {
            assertTrue(isNewerReading(reading(11, 1f, 2f), last, private))
            assertFalse(isNewerReading(reading(9, 5f, 6f), last, private))
            assertFalse(isNewerReading(reading(10, 1f, 2f), last, private))
            assertFalse(isNewerReading(last.withAccuracy(SensorAccuracy.LOW), last, private))
            // 时间戳不走的传感器，数变了就是新的
            assertTrue(isNewerReading(reading(10, 1f, 3f), last, private))
            assertFalse(isNewerReading(last, reading(3_000_000_000, 5f, 6f), private))
        }
        // 时钟从头来过的传感器：早得太多，不会是刚发过的。标准传感器不会这样，早得多的是系统补发的旧读数
        assertTrue(isNewerReading(last, reading(60_000_000_000, 1f, 2f), clockMayRestart = true))
        assertFalse(isNewerReading(last, reading(60_000_000_000, 1f, 2f), clockMayRestart = false))
    }

    @Test
    fun `a reading repeated from long ago does not come back after a newer one`() = runTest {
        // 光线十几秒没变，打开更快的页面：新的监听器先收到系统补发的那条旧的；这时光变了，旧的监听器先发了出去
        fun lux(seconds: Long, value: Float) =
            SensorReading(floatArrayOf(value), seconds * 1_000_000_000, SensorAccuracy.HIGH, null)
        val listeners = mutableMapOf<Int, SendChannel<SensorReading>>()
        val shared = RateSharedFlow<SensorReading>(
            MutableStateFlow(true),
            backgroundScope,
            isNewer = { reading, than -> isNewerReading(reading, than, clockMayRestart = false) },
        ) { period ->
            callbackFlow {
                listeners[period] = channel
                awaitClose { listeners -= period }
            }
        }
        val got = mutableListOf<Float>()
        backgroundScope.launch { shared.at(RECORDING).collect { got += it.values[0] } }
        runCurrent()
        listeners.getValue(RECORDING).trySend(lux(1, 120f))
        runCurrent()
        backgroundScope.launch { shared.at(FAST).collect { } }
        runCurrent()
        listeners.getValue(RECORDING).trySend(lux(16, 300f))
        listeners.getValue(FAST).trySend(lux(1, 120f))
        listeners.getValue(FAST).trySend(lux(16, 300f))
        runCurrent()
        listeners.getValue(FAST).trySend(lux(17, 310f))
        runCurrent()
        assertEquals(setOf(FAST), listeners.keys)
        assertEquals(listOf(120f, 300f, 310f), got)
    }

    private companion object {
        const val RECORDING = SENSOR_PERIOD_MICROS
        const val FAST = 5_000
        const val FASTER = 2_500
    }
}
